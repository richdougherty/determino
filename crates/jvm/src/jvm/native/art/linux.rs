//! `libcore.io.Linux`: the system's calls as Android's library makes them. What isn't here stops by name.

use super::bionic::Bionic as Libc;
use super::{ERRNO, TEXT};
use crate::jvm::flavour::Flavour;
use crate::jvm::instructions::Until as Wait;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::{Sys as Call_, What};
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use crate::net::sockets::options;
use Ins::{Sys, *};

const DESCRIPTOR: &str = "java/io/FileDescriptor";
const INET: &str = "java/net/InetAddress";
const SOCKET_ADDRESS: &str = "java/net/InetSocketAddress";
const PAGE: i64 = 4096;
const AF_INET: i64 = 2;
const EINTR: i64 = 4;
const EBADF: i64 = 9;
const EINVAL: i64 = 22;

/// Numbers of Linux's for `fcntl` and `ioctl`, and what they ask for.
const NEW_NUMBERS: [i64; 2] = [0, 1030];
const SET_FLAGS: i64 = 4;
const DOES_NOT_WAIT: i64 = 0x800;
const HOW_MUCH: i64 = 0x541b;
const AND: Ins = Do(Ty::Int, self::Do::And);

/// Where the C library looks for programs when nothing else is said; the first process sets it as `PATH`.
const PATH: &str = "/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/apex/com.android.virt/bin:\
                    /system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin";

/// What the system's first process gives to all others: where its parts are.
const VARIABLES: [(&str, &str); 11] = [
    ("PATH", PATH),
    ("ANDROID_BOOTLOGO", "1"),
    ("ANDROID_ROOT", "/system"),
    ("ANDROID_ASSETS", "/system/app"),
    ("ANDROID_DATA", "/data"),
    ("ANDROID_STORAGE", "/storage"),
    ("ANDROID_ART_ROOT", "/apex/com.android.art"),
    ("ANDROID_I18N_ROOT", "/apex/com.android.i18n"),
    ("ANDROID_TZDATA_ROOT", "/apex/com.android.tzdata"),
    ("EXTERNAL_STORAGE", "/sdcard"),
    ("ASEC_MOUNTPOINT", "/mnt/asec"),
];

/// The two numbers by which the system knows an option.
fn option(of: u32) -> [Ins; 2] {
    [Const((of >> 16) as i64), Const((of & 0xffff) as i64)]
}

impl Jvm {
    /// What it is given as its environment, and on Android what every process there has.
    pub fn has_environment(&mut self, all: &[String]) {
        let given = |name: &str| all.iter().any(|e| e.split_once('=').is_some_and(|e| e.0 == name));
        let more = VARIABLES.iter().filter(|v| self.flavour == Flavour::Art && !given(v.0));
        let more = more.map(|(name, value)| format!("{name}={value}")).collect::<Vec<_>>();
        self.environment = [all, &more].concat();
    }

    /// Throws the ErrnoException for an answer below zero, which it is given.
    pub(super) fn throws_errno(&mut self, of: &str) -> u32 {
        let name = format!("what Android throws of a {of} that failed");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let code = [self.refer(Ref::New(ERRNO.into())), Dup(1, 0), self.refer(Ref::Text(of.into())), Local(0)];
        let mut code = [&code[..], &[Const(-1), Do(Ty::Int, self::Do::Mul)]].concat();
        code.extend([self.refer(call(SPECIAL, ERRNO, "<init>(Ljava/lang/String;I)V")), Throw]);
        self.made(&name, 1, 1, code)
    }

    /// The same of a call that waits: where a signal ended it, somebody has closed the file or the socket.
    pub(super) fn throws_closed(&mut self, of: &str, is_net: bool) -> u32 {
        let name = format!("what Android throws of a {of} that failed or was ended, {is_net}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let closed = match is_net {
            true => self.thrower("java/net/SocketException", Some("Socket closed".into())),
            false => self.thrower("java/io/InterruptedIOException", Some(format!("{of} interrupted"))),
        };
        let errno = self.throws_errno(of);
        let mut code = Code::new(&[Local(0), Const(-EINTR), IfTwo(self::If::Ne, label(0)), Call(closed)]);
        let code = code.mark(0).add(&[Local(0), Call(errno)]).end();
        self.made(&name, 1, 1, code)
    }

    /// The bytes of the path in this local, or what it throws for null.
    pub(super) fn path(&mut self, local: u16) -> [Ins; 2] {
        let name = "the bytes of a path";
        let made = self.method_names.get(name).copied().unwrap_or_else(|| {
            let none = self.thrower("java/lang/NullPointerException", None);
            let bytes = self.refer(call(VIRTUAL, TEXT, "getBytes()[B"));
            let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Call(none)]);
            let code = code.mark(0).add(&[Local(0), bytes, ReturnValue]).end();
            self.made(name, 1, 1, code)
        });
        [Local(local), Call(made)]
    }

    pub(super) fn number_in(&mut self, local: u16) -> [Ins; 2] {
        [Local(local), self.get(DESCRIPTOR, "descriptor", "I")]
    }

    /// A FileDescriptor of the number on top.
    pub(super) fn descriptor_of(&mut self) -> Ins {
        let name = "a FileDescriptor of a number";
        let made = self.method_names.get(name).copied().unwrap_or_else(|| {
            let new = [self.refer(Ref::New(DESCRIPTOR.into())), Dup(1, 0)];
            let init = self.refer(call(SPECIAL, DESCRIPTOR, "<init>()V"));
            let put = self.refer(call(VIRTUAL, DESCRIPTOR, "setInt$(I)V"));
            let code = [&new[..], &[init, SetLocal(1), Local(1), Local(0), put, Local(1), ReturnValue]].concat();
            self.made(name, 1, 2, code)
        });
        Call(made)
    }

    /// The place that a `byte[]` or a direct buffer in this local and an index in the next one are. From then on the two have
    /// an array and an index, or 0 and an address. Labels from 80 on and from 120 on, two
    /// for each local. `is_counted`: how many they are is in the local behind.
    pub(super) fn place_of_bytes(&mut self, code: &mut Code, of: u16, is_counted: bool) {
        let is_array = self.refer(Ref::InstanceOf("[B".into()));
        let address = self.get("java/nio/Buffer", "address", "J");
        let none = self.thrower("java/lang/NullPointerException", None);
        let no = 80 + 2 * of as u32;
        code.add(&[Local(of), If(self::If::Ne, label(no)), Call(none)]).mark(no);
        code.add(&[Local(of), is_array, If(self::If::Ne, label(no + 1)), Local(of), address]);
        code.add(&[Local(of + 1), Convert(Ty::Int, Ty::Long), Do(Ty::Long, self::Do::Add), Pop(1), SetLocal(of + 1)]);
        code.add(&[Const(0), SetLocal(of), Goto(label(no + 40))]).mark(no + 1);
        if is_counted {
            // The library looks at no bounds.
            let (wrong, or) = (self.unmodelled("bytes beside an array, on Android"), Do(Ty::Int, self::Do::Or));
            code.add(&[Local(of + 1), Local(of + 2), or, If(self::If::Lt, label(no + 41))]);
            code.add(&[Local(of), Length, Local(of + 1), Do(Ty::Int, self::Do::Sub), Local(of + 2)]);
            code.add(&[IfTwo(self::If::Ge, label(no + 40))]).mark(no + 41).add(&[wrong]);
        }
        code.mark(no + 40);
    }

    /// The InetAddress of the four numbers on top.
    pub(super) fn address_of(&mut self) -> Ins {
        self.address_with(false)
    }

    /// And above them the number of the interface that it is of, or 0.
    fn address_with(&mut self, scope: bool) -> Ins {
        let name = match scope {
            false => "an InetAddress of four numbers on Android",
            true => "an InetAddress of four numbers and an interface on Android",
        };
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let of = "getByAddress(Ljava/lang/String;[BI)Ljava/net/InetAddress;";
        let of = self.refer(call(STATICALLY, INET, of));
        let bytes = self.refer(Ref::NewArray("[B".into()));
        let mut code = Code::new(&[]);
        for (local, want) in [(0, 0), (1, 0), (2, 0xffff)] {
            code.add(&[Local(local), Const(want), IfTwo(self::If::Ne, label(0))]);
        }
        let fill = |code: &mut Code, from: u16, count: i64| {
            code.add(&[Const(count), bytes, SetLocal(5)]);
            for i in 0..count {
                let shift = [Const(24 - i % 4 * 8), Do(Ty::Int, self::Do::Shr), PutElement(Element::Byte)];
                code.add(&[Local(5), Const(i), Local(from + i as u16 / 4)]).add(&shift);
            }
            code.add(&[Const(0), Local(5), if scope { Local(4) } else { Const(0) }, of, ReturnValue]);
        };
        fill(&mut code, 3, 4);
        code.mark(0);
        fill(&mut code, 0, 16);
        let code = code.end();
        Call(self.made(name, 4 + scope as u32, 6, code))
    }

    /// An InetSocketAddress of a port and, on top, four numbers.
    pub(super) fn socket_address_of(&mut self) -> Ins {
        let name = "an InetSocketAddress of numbers on Android";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let new = [self.refer(Ref::New(SOCKET_ADDRESS.into())), Dup(1, 0)];
        let init = self.refer(call(SPECIAL, SOCKET_ADDRESS, "<init>(Ljava/net/InetAddress;I)V"));
        let of = self.address_of();
        let code = [&new[..], &[Local(1), Local(2), Local(3), Local(4), of, Local(0), init, ReturnValue]].concat();
        Call(self.made(name, 5, 5, code))
    }

    /// The four numbers of the InetAddress in this local, for the socket in that one. That IPv4 has no address is the same
    /// of IPv6, if the socket is of that. Labels from 90 on.
    pub(super) fn numbers(&mut self, code: &mut Code, socket: u16, local: u16, scratch: u16) {
        let none = self.thrower("java/lang/NullPointerException", None);
        let bytes = self.refer(call(VIRTUAL, INET, "getAddress()[B"));
        code.add(&[Local(local), If(self::If::Ne, label(90)), Call(none)]).mark(90);
        code.add(&[Local(local), bytes, SetLocal(scratch)]);
        code.add(&[Local(scratch), Length, Const(4), IfTwo(self::If::Eq, label(91))]);
        code.add(&crate::jvm::native::net::numbers_of_bytes(scratch, true)).add(&[Goto(label(92))]).mark(91);
        let all = crate::jvm::native::net::numbers_of_bytes(scratch, false);
        let (before, number) = all.split_at(3);
        code.add(number).add(&[If(self::If::Ne, label(93))]).add(&self.number_in(socket));
        code.add(&option(options::FAMILY)).add(&[Sys(Call_::Option), Pop(1), Const(AF_INET)]);
        code.add(&[IfTwo(self::If::Eq, label(93)), Const(0), Const(0), Const(0), Const(0)]);
        code.add(&[Goto(label(92))]).mark(93).add(before).add(number).mark(92);
    }

    /// What is in an InetSocketAddress: the InetAddress and the port go into two locals.
    pub(super) fn parts_of_address(&mut self, code: &mut Code, local: u16, to: u16) {
        let is = self.refer(Ref::InstanceOf(SOCKET_ADDRESS.into()));
        let (ip, port) = ("getAddress()Ljava/net/InetAddress;", "getPort()I");
        let [ip, port] = [ip, port].map(|m| self.refer(call(VIRTUAL, SOCKET_ADDRESS, m)));
        let other = self.unmodelled("a socket's address of another kind than InetSocketAddress, on Android");
        code.add(&[Local(local), is, If(self::If::Ne, label(95)), other]).mark(95);
        code.add(&[Local(local), ip, SetLocal(to), Local(local), port, SetLocal(to + 1)]);
    }

    /// Fills the InetSocketAddress in this local, if there is one, with the four numbers and the port in the five locals
    /// from `from` on. Labels from 97 on.
    pub(super) fn fills_address(&mut self, code: &mut Code, local: u16, from: u16) {
        let holder = "java/net/InetSocketAddress$InetSocketAddressHolder";
        let of = self.get(SOCKET_ADDRESS, "holder", &format!("L{holder};"));
        let is = self.refer(Ref::InstanceOf(SOCKET_ADDRESS.into()));
        code.add(&[Local(local), is, If(self::If::Eq, label(97)), Local(local), of]);
        code.add(&[Local(from), Local(from + 1), Local(from + 2), Local(from + 3), self.address_of()]);
        code.add(&[self.put(holder, "addr", "Ljava/net/InetAddress;")]);
        code.add(&[Local(local), of, Local(from + 4), self.put(holder, "port", "I")]).mark(97);
    }

    /// A StructStat of what Stat left.
    fn stat(&mut self) -> Vec<Ins> {
        let (class, time) = ("android/system/StructStat", "android/system/StructTimespec");
        let base = 8;
        let mut code = vec![Pop(1)];
        // The mode, the number of the file, how many names, the size, and when it was changed.
        code.extend((0..5).map(|i| SetLocal(base + i)));
        let init = self.refer(call(SPECIAL, time, "<init>(JJ)V"));
        code.extend([self.refer(Ref::New(time.into())), Dup(1, 0)]);
        for what in [self::Do::Div, self::Do::Rem] {
            code.extend([Local(base + 4), Const(0), ConstWide(1_000_000_000), Do(Ty::Long, what)]);
        }
        code.extend([init, SetLocal(base + 5)]);
        let wide = |local: u16| [Local(local), Const(0)];
        code.extend([self.refer(Ref::New(class.into())), Dup(1, 0), ConstWide(65024)]);
        code.extend(wide(base + 1));
        code.push(Local(base));
        code.extend(wide(base + 2));
        code.extend([Const(0), Const(0), ConstWide(0)]);
        code.extend(wide(base + 3));
        code.extend([Local(base + 5); 3]);
        code.push(ConstWide(PAGE));
        code.extend(wide(base + 3));
        code.extend([ConstWide(PAGE - 1), Do(Ty::Long, self::Do::Add), ConstWide(PAGE), Do(Ty::Long, self::Do::Div)]);
        code.extend([ConstWide(8), Do(Ty::Long, self::Do::Mul)]);
        let times = format!("L{time};").repeat(3);
        code.extend([self.refer(call(SPECIAL, class, &format!("<init>(JJIJIIJJ{times}JJ)V"))), ReturnValue]);
        code
    }

    /// A StructStatVfs of what Space left: how many pages are free, and how many there are. Simple: there is always room
    /// for more files.
    fn space(&mut self) -> Vec<Ins> {
        let class = "android/system/StructStatVfs";
        let mut code = vec![Pop(1), SetLocal(8), SetLocal(9), self.refer(Ref::New(class.into())), Dup(1, 0)];
        code.extend([ConstWide(PAGE), ConstWide(PAGE), Local(9), Const(0), Local(8), Const(0), Local(8), Const(0)]);
        code.extend([1 << 24, 1 << 23, 1 << 23, 1, 4096, 255].map(ConstWide));
        code.extend([self.refer(call(SPECIAL, class, "<init>(JJJJJJJJJJJ)V")), ReturnValue]);
        code
    }

    pub(super) fn art_linux(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (name, _) = method.split_once('(')?;
        // 17 has the same under names of their own, without an object.
        let plain = name.strip_prefix("nativeG").map(|n| format!("g{n}"));
        let name = plain.as_deref().unwrap_or(name);
        if let Some(code) = self.art_sockets(name, method) {
            return Some(code);
        }
        let wrong = self.throws_errno(match name {
            "fcntlInt" | "fcntlVoid" => "fcntl",
            "ioctlInt" => "ioctl",
            _ => name,
        });
        let int = |n: i64| Some(vec![Const(n), ReturnValue]);
        let mut code = Code::new(&[]);
        Some(match name {
            "getenv" => vec![Local(1), Bionic(Libc::Variable), ReturnValue],
            "environ" => {
                let array = self.refer(Ref::NewArray("[Ljava/lang/String;".into()));
                code.add(&[Bionic(Libc::Variables), array, SetLocal(1), Const(0), SetLocal(2)]).mark(0);
                code.add(&[Local(2), Local(1), Length, IfTwo(self::If::Ge, label(1)), Local(1), Local(2), Local(2)]);
                code.add(&[Bionic(Libc::VariableAt), PutElement(Element::Reference), Inc(2, 1), Goto(label(0))]);
                code.mark(1).add(&[Local(1), ReturnValue]).end()
            }
            // The user of whom `dalvikvm` is a program: root, as on a computer's own shell.
            "getuid" | "geteuid" | "getgid" | "getegid" => return int(0),
            "uname" => {
                let d = format!("({})V", "Ljava/lang/String;".repeat(5));
                let of = ["Linux", "localhost", "6.18.44", "#1 SMP PREEMPT", "x86_64"].map(Ok);
                self.made_of("android/system/StructUtsname", &d, &of)
            }
            "getpid" => vec![Sys(Call_::Me), ReturnValue],
            "getppid" => vec![Sys(Call_::Me), Sys(Call_::Parent), ReturnValue],
            "gettid" => {
                code.add(&[Sys(Call_::Me), CurrentCarrier, ThreadNumber, Do(Ty::Int, self::Do::Add), Const(1)]);
                code.add(&[Do(Ty::Int, self::Do::Sub), ReturnValue]).end()
            }
            "kill" => code.add(&[Local(1), Local(2), Sys(Call_::Signals)]).or(wrong, &[]).add(&[Pop(1), Return]).end(),
            "readNoThrow" => {
                self.place_of_bytes(&mut code, 2, true);
                let call = Sys(Call_::Read { at: false });
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Local(4), call, ReturnValue]).end()
            }
            // The upper byte of a tag is the kind of its owner.
            "nativeAndroid_fdsan_get_tag_value" => {
                let shift = |d| [Const(8), Do(Ty::Long, d)];
                code.add(&[LocalWide(0)])
                    .add(&shift(self::Do::Shl))
                    .add(&shift(self::Do::Ushr))
                    .add(&[ReturnWide])
                    .end()
            }
            "strerror" => vec![Local(1), Bionic(Libc::Error), ReturnValue],
            "strsignal" => vec![Local(1), Bionic(Libc::Signal), ReturnValue],
            "gai_strerror" => vec![Local(1), Bionic(Libc::Search), ReturnValue],
            "sysconf" => {
                // How many files may be open; the processors there are and those that run; the pages, and the free ones. The
                // heap of ART is in them, but how much is free is nobody's to count on.
                let pages = (4i64 << 30) / PAGE;
                code.add(&[Local(1), Const(5), IfTwo(self::If::Ne, label(0)), MostOpen, Const(0), ReturnWide]).mark(0);
                let processors = Ins::Processors;
                for (i, n) in [(1, 96), (2, 97)] {
                    code.add(&[Local(1), Const(n), IfTwo(self::If::Ne, label(i)), processors, Const(0), ReturnWide]);
                    code.mark(i);
                }
                for (i, n, is) in [(3, 98, pages), (4, 99, pages / 2)] {
                    code.add(&[Local(1), Const(n), IfTwo(self::If::Ne, label(i)), ConstWide(is), ReturnWide]).mark(i);
                }
                code.add(&[Local(1), Bionic(Libc::Config), SetLocalWide(3)]);
                code.add(&[LocalWide(3), ConstWide(i64::MIN), Compare(Ty::Long, 0), If(self::If::Ne, label(5))]);
                code.add(&[Const(-EINVAL), Call(wrong)]).mark(5).add(&[LocalWide(3), ReturnWide]).end()
            }
            "getrlimit" => {
                // Simple: only how many files may be open has a limit.
                let class = "android/system/StructRlimit";
                code.add(&[self.refer(Ref::New(class.into())), Dup(1, 0), Local(1), Const(7)]);
                code.add(&[IfTwo(self::If::Ne, label(0)), MostOpen, Const(0), MostOpen, Const(0), Goto(label(1))]);
                code.mark(0).add(&[ConstWide(-1), ConstWide(-1)]).mark(1);
                code.add(&[self.refer(call(SPECIAL, class, "<init>(JJ)V")), ReturnValue]).end()
            }
            "open" => {
                let (path, made) = (self.path(1), self.descriptor_of());
                code.add(&path).add(&[Local(2), Local(3), Sys(Call_::Open)]).or(wrong, &[]);
                code.add(&[made, ReturnValue]).end()
            }
            // The number is taken from the object before it can fail.
            "close" => {
                let none = self.thrower("java/lang/NullPointerException", Some("null fd".into()));
                let owner = self.refer(call(VIRTUAL, DESCRIPTOR, "getOwnerId$()J"));
                code.add(&[Local(1), If(self::If::Ne, label(1)), Call(none)]).mark(1);
                code.add(&self.number_in(1)).add(&[SetLocal(2), Local(1), Const(-1)]);
                code.add(&[self.put(DESCRIPTOR, "descriptor", "I"), Local(2), Local(1), owner]);
                code.add(&[ConstWide(0), Bionic(Libc::ExchangeOwner), Local(2), Sys(Call_::Close)]).or(wrong, &[]);
                // It answers if it isn't over yet.
                code.add(&[SetLocal(3), Local(3), If(self::If::Eq, label(0))]);
                code.add(&[Local(3), Local(3), Sys(Call_::LingersUntil), Sys(Call_::Lingers), Pop(1)]);
                code.mark(0).add(&[Return]).end()
            }
            "readBytes" | "writeBytes" | "preadBytes" | "pwriteBytes" => {
                let at = name.starts_with('p');
                let (of, call) = match name.trim_start_matches('p') {
                    "readBytes" => (if at { "pread64" } else { "read" }, Call_::Read { at }),
                    _ => (if at { "pwrite64" } else { "write" }, Call_::Write { at }),
                };
                let wrong = self.throws_closed(of, false);
                self.place_of_bytes(&mut code, 2, true);
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Local(4)]);
                if at {
                    code.add(&[Local(5)]);
                }
                code.add(&[Sys(call)]).or(wrong, &[]).add(&[ReturnValue]).end()
            }
            "lseek" => {
                code.add(&self.number_in(1)).add(&[Local(2), Local(4), Sys(Call_::Seek)]).or(wrong, &[]);
                code.add(&[Const(0), ReturnWide]).end()
            }
            "ftruncate" => {
                code.add(&self.number_in(1)).add(&[Local(2), Sys(Call_::Resize)]).or(wrong, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            "fsync" | "fdatasync" => {
                let only = Const((name == "fdatasync") as i64);
                code.add(&self.number_in(1)).add(&[only, Sys(Call_::Sync)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "stat" | "lstat" => {
                let call = if name == "stat" { Call_::Stat { path: true } } else { Call_::StatItself };
                code.add(&self.path(1)).add(&[Sys(call)]).or(wrong, &[]).add(&self.stat()).end()
            }
            "fstat" => {
                code.add(&self.number_in(1)).add(&[Sys(Call_::Stat { path: false })]).or(wrong, &[]);
                code.add(&self.stat()).end()
            }
            "statvfs" => code.add(&self.path(1)).add(&[Sys(Call_::Space)]).or(wrong, &[]).add(&self.space()).end(),
            "fstatvfs" => {
                code.add(&self.number_in(1))
                    .add(&[Sys(Call_::PathOf)])
                    .or(wrong, &[])
                    .add(&[Pop(1), Sys(Call_::Space)]);
                code.or(wrong, &[]).add(&self.space()).end()
            }
            "access" => {
                code.add(&self.path(1)).add(&[Local(2), Sys(Call_::May)]).or(wrong, &[]);
                code.add(&[Const(1), ReturnValue]).end()
            }
            "mkdir" | "chmod" => {
                let call = if name == "mkdir" { Call_::MakeDirectory } else { Call_::Mode };
                code.add(&self.path(1)).add(&[Local(2), Sys(call)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "fchmod" => {
                code.add(&self.number_in(1)).add(&[Local(2), Sys(Call_::ModeOf)]).or(wrong, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            "unlink" => {
                let call = Sys(Call_::Remove { directory: false });
                code.add(&self.path(1)).add(&[call]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            // The C library's: a file goes, and a directory too if nothing is in it.
            "remove" => {
                let (path, dir) = (self.path(1), 0o040000);
                let gone = |directory| Sys(Call_::Remove { directory });
                code.add(&path).add(&[Sys(Call_::StatItself)]).or(wrong, &[]).add(&[Pop(1), Const(0o170000), AND]);
                code.add(&[Const(dir), IfTwo(self::If::Eq, label(0))]).add(&path).add(&[gone(false)]).or(wrong, &[]);
                code.add(&[Return]).mark(0).add(&path).add(&[gone(true)]).or(wrong, &[]).add(&[Return]).end()
            }
            "rename" | "link" | "symlink" => {
                let call = match name {
                    "rename" => Call_::Rename,
                    "link" => Call_::Link,
                    _ => Call_::MakeLink,
                };
                code.add(&self.path(1)).add(&self.path(2)).add(&[Sys(call)]).or(wrong, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            "readlink" | "realpath" => {
                let call = if name == "readlink" { Call_::LinkTo } else { Call_::Real { must: true } };
                code.add(&self.path(1)).add(&[Sys(call)]).or(wrong, &[]).add(&[Pop(1), SetLocal(2)]);
                code.add(&self.text_of(2)).add(&[ReturnValue]).end()
            }
            "isatty" => code.add(&self.number_in(1)).add(&[Sys(Call_::IsTerminal), ReturnValue]).end(),
            "dup" => {
                let made = self.descriptor_of();
                code.add(&self.number_in(1)).add(&[Sys(Call_::Twin)]).or(wrong, &[]).add(&[made, ReturnValue]).end()
            }
            "dup2" => {
                let made = self.descriptor_of();
                code.add(&self.number_in(1)).add(&[Local(2), Sys(Call_::Same)]).or(wrong, &[]);
                code.add(&[Pop(1), Local(2), made, ReturnValue]).end()
            }
            "pipe2" => {
                let made = self.descriptor_of();
                code.add(&[Sys(Call_::Make(What::Pipe))]).or(wrong, &[]).add(&[SetLocal(2), SetLocal(3)]);
                code.add(&[Local(1), Const(DOES_NOT_WAIT), AND, If(self::If::Eq, label(0))]);
                for n in [2, 3] {
                    code.add(&[Local(n), Const(0), Sys(Call_::Waits)]).or(wrong, &[]).add(&[Pop(1)]);
                }
                code.mark(0).add(&[Const(2), self.refer(Ref::NewArray(format!("[L{DESCRIPTOR};")))]);
                for (i, n) in [(0, 2), (1, 3)] {
                    code.add(&[Dup(1, 0), Const(i), Local(n), made, PutElement(Element::Reference)]);
                }
                code.add(&[ReturnValue]).end()
            }
            // Simple: all files end at a new program, and are open for both; only whether calls wait can be changed.
            "fcntlVoid" | "fcntlInt" => {
                for (i, n) in (0..).zip(NEW_NUMBERS) {
                    code.add(&[Local(2), Const(n), IfTwo(self::If::Ne, label(i))]).add(&self.number_in(1));
                    code.add(&[Sys(Call_::Twin)]).or(wrong, &[]).add(&[ReturnValue]).mark(i);
                }
                for (i, (command, is)) in (2..).zip([(1, 1), (2, 0), (3, 2)]) {
                    code.add(&[Local(2), Const(command), IfTwo(self::If::Ne, label(i)), Const(is), ReturnValue]);
                    code.mark(i);
                }
                if name == "fcntlInt" {
                    code.add(&[Local(2), Const(SET_FLAGS), IfTwo(self::If::Ne, label(5))]).add(&self.number_in(1));
                    code.add(&[Local(3), Const(DOES_NOT_WAIT), AND, If(self::If::Eq, label(6)), Const(0)]);
                    code.add(&[Goto(label(7))]).mark(6).add(&[Const(1)]).mark(7).add(&[Sys(Call_::Waits)]);
                    code.or(wrong, &[]).add(&[ReturnValue]).mark(5);
                }
                code.add(&[self.unmodelled("this command of fcntl on Android")]).end()
            }
            "ioctlInt" => {
                code.add(&[Local(2), Const(HOW_MUCH), IfTwo(self::If::Eq, label(0))]);
                code.add(&[self.unmodelled("this command of ioctl on Android")]).mark(0);
                code.add(&self.number_in(1)).add(&[Sys(Call_::Left)]).or(wrong, &[]).add(&[ReturnValue]).end()
            }
            "chown" | "lchown" => {
                code.add(&self.path(1)).add(&[Local(2), Local(3), Sys(Call_::Owner { itself: name == "lchown" })]);
                code.or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "fchown" => {
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Sys(Call_::OwnerOf)]).or(wrong, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            "mlock" | "munlock" => vec![Return],
            "mmap" => {
                let shared_or_own = [Local(6), Const(2), AND, If(self::If::Eq, label(1)), Const(1)];
                // Without a file it is as with one that nobody has a name for.
                let (nameless, maps) = (Sys(Call_::Make(What::Memory)), Sys(Call_::Map));
                code.add(&[
                    Local(7),
                    If(self::If::Ne, label(0)),
                    Local(6),
                    Const(0x20),
                    AND,
                    If(self::If::Ne, label(3)),
                ]);
                code.add(&[Const(-EBADF), Call(wrong)]).mark(3).add(&[nameless]).or(wrong, &[]).add(&[SetLocal(10)]);
                code.add(&[Local(10), LocalWide(3), Pop(1), Sys(Call_::Resize)]).or(wrong, &[]).add(&[Pop(1)]);
                code.add(&[Local(10), ConstWide(0), LocalWide(3), Const(1), Const(1), maps, SetLocal(11), Local(10)]);
                code.add(&[Sys(Call_::Close), Pop(1), Local(11)]).or(wrong, &[]).add(&[Const(0), ReturnWide]);
                code.mark(0).add(&self.number_in(7)).add(&[LocalWide(8), LocalWide(3), Local(5), Const(2), AND]);
                code.add(&shared_or_own).add(&[Goto(label(2))]).mark(1).add(&[Const(0)]).mark(2);
                code.add(&[Sys(Call_::Map)]).or(wrong, &[]).add(&[Const(0), ReturnWide]).end()
            }
            "munmap" | "msync" => {
                let call = if name == "munmap" { Call_::Unmap } else { Call_::SyncMapped };
                code.add(&[LocalWide(1), LocalWide(3), Sys(call)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            _ => return self.art_calls(name),
        })
    }

    fn art_sockets(&mut self, name: &str, method: &str) -> Option<Vec<Ins>> {
        let mut code = Code::new(&[]);
        Some(match name {
            "socket" => {
                let wrong = self.throws_errno(name);
                let made = self.descriptor_of();
                let makes = [What::StreamOfSix, What::DatagramOfSix, What::Stream, What::Datagram, What::Path];
                code.add(&[Local(1), Local(2), Local(3), Bionic(Libc::KindOfSocket)])
                    .or(wrong, &[])
                    .add(&[SetLocal(5)]);
                code.add(&[Local(2), Const(0xf), AND, SetLocal(4)]);
                for (i, what) in (0..).zip(makes) {
                    code.add(&[Local(5), Const(i), IfTwo(self::If::Ne, label(i as u32)), Sys(Call_::Make(what))]);
                    code.add(&[Goto(label(9))]).mark(i as u32);
                }
                code.add(&[self.unmodelled("a socket of this kind on Android")]).mark(9).or(wrong, &[]);
                code.add(&[SetLocal(5), Local(2), Const(DOES_NOT_WAIT), AND, If(self::If::Eq, label(10))]);
                code.add(&[Local(5), Const(0), Sys(Call_::Waits)]).or(wrong, &[]).add(&[Pop(1)]).mark(10);
                // One for datagrams hears all groups of its family, until it is told not to. Of IPv4 one of IPv6 doesn't.
                code.add(&[Local(4), Const(2), IfTwo(self::If::Ne, label(11)), Local(5)]);
                code.add(&[Local(1), Const(AF_INET), IfTwo(self::If::Eq, label(12))])
                    .add(&option(options::GROUPS_ALL_SIX));
                code.add(&[Goto(label(13))]).mark(12).add(&option(options::GROUPS_ALL)).mark(13);
                code.add(&[Const(1), Sys(Call_::SetOption)]).or(wrong, &[]);
                code.add(&[Pop(1)]).mark(11).add(&[Local(5), made, ReturnValue]).end()
            }
            "bind" | "connect" => {
                let wrong = self.throws_closed(name, true);
                if method.contains("SocketAddress;)") {
                    let class = "android/system/UnixSocketAddress";
                    let (is, path) = (self.refer(Ref::InstanceOf(class.into())), self.get(class, "sun_path", "[B"));
                    let call = if name == "bind" { Call_::BindPath } else { Call_::ConnectPath };
                    code.add(&[Local(2), is, If(self::If::Eq, label(20)), Local(2), path, Length]);
                    code.add(&[If(self::If::Eq, label(21)), Local(2), path, Const(0), GetElement(Element::Byte)]);
                    code.add(&[If(self::If::Ne, label(22))]).mark(21);
                    code.add(&[self.unmodelled("a socket's name that is no path")]).mark(22);
                    code.add(&self.number_in(1)).add(&[Local(2), path, Sys(call)]).or(wrong, &[]);
                    code.add(&[Pop(1), Return]).mark(20);
                    self.parts_of_address(&mut code, 2, 2);
                }
                if name == "connect" {
                    // That of no family ends what was.
                    let holder = "java/net/InetAddress$InetAddressHolder";
                    let none = self.thrower("java/lang/NullPointerException", None);
                    code.add(&[Local(2), If(self::If::Ne, label(1)), Call(none)]).mark(1);
                    code.add(&[Local(2), self.get(INET, "holder", &format!("L{holder};"))]);
                    code.add(&[self.get(holder, "family", "I"), If(self::If::Ne, label(0))]).add(&self.number_in(1));
                    code.add(&[Sys(Call_::Disconnect)]).or(wrong, &[]).add(&[Pop(1), Return]).mark(0);
                }
                code.add(&self.number_in(1));
                self.numbers(&mut code, 1, 2, 5);
                let call = if name == "bind" { Call_::Bind } else { Call_::Connect };
                code.add(&[Local(3), Sys(call)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "listen" | "shutdown" => {
                let wrong = self.throws_errno(name);
                let call = if name == "listen" { Call_::Listen } else { Call_::Shutdown };
                if name == "shutdown" {
                    code.add(&[Local(2), If(self::If::Lt, label(0)), Local(2), Const(2)]);
                    code.add(&[IfTwo(self::If::Le, label(1))]).mark(0).add(&[Const(-EINVAL), Call(wrong)]).mark(1);
                }
                code.add(&self.number_in(1)).add(&[Local(2), Sys(call)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "accept" => {
                let (wrong, made) = (self.throws_closed(name, true), self.descriptor_of());
                code.add(&self.number_in(1)).add(&[Sys(Call_::Accept)]).or(wrong, &[]).add(&[SetLocal(8)]);
                code.add(&[3, 2, 1, 0].map(|i| SetLocal(3 + i))).add(&[SetLocal(7)]);
                self.fills_address(&mut code, 2, 3);
                code.add(&[Local(8), made, ReturnValue]).end()
            }
            // With or without an address; and with one, that of an InetSocketAddress or in two parts.
            "sendtoBytes" => {
                let wrong = self.throws_closed("sendto", true);
                self.place_of_bytes(&mut code, 2, true);
                code.add(&[Local(6), If(self::If::Eq, label(0))]);
                if method.contains("SocketAddress;)") {
                    self.parts_of_address(&mut code, 6, 6);
                }
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Local(4)]);
                self.numbers(&mut code, 1, 6, 8);
                code.add(&[Local(7), Local(5), Sys(Call_::SendTo)]).or(wrong, &[]).add(&[ReturnValue]).mark(0);
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Local(4)]).add(&[Const(0); 4]);
                code.add(&[Const(-1), Local(5), Sys(Call_::SendTo)]).or(wrong, &[]).add(&[ReturnValue]).end()
            }
            "recvfromBytes" | "recvfromNoThrow" => {
                self.place_of_bytes(&mut code, 2, true);
                // What has a path, or no end that tells, comes without one.
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Local(4), Local(5), Sys(Call_::ReceiveAs)]);
                if name == "recvfromBytes" {
                    code.or(self.throws_closed("recvfrom", true), &[]);
                } else {
                    code.add(&[Dup(1, 0), If(self::If::Ge, label(0)), ReturnValue]).mark(0);
                }
                code.add(&[SetLocal(12), SetLocal(13)]);
                code.add(&[3, 2, 1, 0].map(|i| SetLocal(7 + i))).add(&[SetLocal(11)]);
                code.add(&[Local(13), If(self::If::Eq, label(1))]);
                self.fills_address(&mut code, 6, 7);
                code.mark(1).add(&[Local(12), ReturnValue]).end()
            }
            "getsockname" | "getpeername" => {
                let wrong = self.throws_errno(name);
                let other = name == "getpeername";
                // What has no process at its other end has no path.
                code.add(&self.number_in(1)).add(&[Sys(Call_::Partner), If(self::If::Lt, label(0))]);
                code.add(&self.number_in(1));
                // One with a path, and a nought behind it; or none.
                let class = "android/system/UnixSocketAddress";
                let more = format!("createFileSystem(Ljava/lang/String;)L{class};");
                let (more, none) =
                    (call(STATICALLY, class, &more), call(STATICALLY, class, &format!("createUnnamed()L{class};")));
                let (more, none) = (self.refer(more), self.refer(none));
                code.add(&[Sys(Call_::PathName { other })]).or(wrong, &[]).add(&[
                    Pop(1),
                    SetLocal(2),
                    Local(2),
                    Length,
                ]);
                code.add(&[If(self::If::Eq, label(1))]).add(&self.text_of(2)).add(&[more, ReturnValue]).mark(1);
                code.add(&[none, ReturnValue]).mark(0).add(&self.number_in(1)).add(&[Sys(Call_::Name { other })]);
                code.or(wrong, &[]);
                code.add(&[Pop(1), self.socket_address_of(), ReturnValue]).end()
            }
            "poll" => {
                let class = "android/system/StructPollfd";
                let (wrong, fd) = (self.throws_closed(name, false), self.get(class, "fd", &format!("L{DESCRIPTOR};")));
                let some = self.unmodelled("poll of several files or none on Android");
                code.add(&[Local(1), Const(0), GetElement(Element::Reference), SetLocal(3), Local(3)]);
                code.add(&[If(self::If::Eq, label(0)), Local(3), fd, If(self::If::Eq, label(0))]);
                code.add(&[Local(1), Length, Const(1), IfTwo(self::If::Eq, label(1)), Local(1), Const(1)]);
                code.add(&[GetElement(Element::Reference), SetLocal(4), Local(4), If(self::If::Eq, label(1))]);
                code.add(&[Local(4), fd, If(self::If::Eq, label(1))]).mark(0).add(&[some]).mark(1);
                // A signal doesn't end it: it asks again, for what the number leads to then, for the rest of the time.
                code.add(&[Local(2), Until(Wait::Poll), SetLocal(6), SetLocal(5), Goto(label(4))])
                    .mark(3)
                    .add(&[Pop(1)]);
                code.mark(4).add(&[Local(3), fd, self.get(DESCRIPTOR, "descriptor", "I")]);
                code.add(&[Local(3), self.get(class, "events", "S"), Local(5), Local(6), Sys(Call_::Poll)]);
                code.add(&[Dup(1, 0), Const(-EINTR), IfTwo(self::If::Eq, label(3))]).or(wrong, &[]).add(&[
                    SetLocal(4),
                    Local(3),
                    Local(4),
                ]);
                code.add(&[self.put(class, "revents", "S"), Local(4), If(self::If::Eq, label(2))]);
                code.add(&[Const(1), ReturnValue]).mark(2).add(&[Const(0), ReturnValue]).end()
            }
            "getsockoptInt" | "getsockoptByte" => {
                let wrong = self.throws_errno("getsockopt");
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Sys(Call_::Option)]).or(wrong, &[]);
                code.add(&[Pop(1), ReturnValue]).end()
            }
            "setsockoptInt" | "setsockoptByte" => {
                let wrong = self.throws_errno("setsockopt");
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Local(4), Sys(Call_::SetOption)]).or(wrong, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            "getsockoptLinger" => {
                let (wrong, class) = (self.throws_errno("getsockopt"), "android/system/StructLinger");
                code.add(&self.number_in(1)).add(&option(options::LINGER)).add(&[Sys(Call_::Option)]).or(wrong, &[]);
                code.add(&[Pop(1), SetLocal(4), self.refer(Ref::New(class.into())), Dup(1, 0), Local(4)]);
                code.add(&[If(self::If::Lt, label(0)), Const(1), Local(4), Goto(label(1))]).mark(0);
                code.add(&[Const(0), Const(0)]).mark(1);
                code.add(&[self.refer(call(SPECIAL, class, "<init>(II)V")), ReturnValue]).end()
            }
            "setsockoptLinger" => {
                let (wrong, class) = (self.throws_errno("setsockopt"), "android/system/StructLinger");
                code.add(&self.number_in(1)).add(&option(options::LINGER));
                code.add(&[Local(4), self.get(class, "l_onoff", "I"), If(self::If::Eq, label(0))]);
                code.add(&[Local(4), self.get(class, "l_linger", "I"), Goto(label(1))]).mark(0).add(&[Const(-1)]);
                code.mark(1).add(&[Sys(Call_::SetOption)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "getsockoptTimeval" => {
                let (wrong, class) = (self.throws_errno("getsockopt"), "android/system/StructTimeval");
                let of = self.refer(call(STATICALLY, class, &format!("fromMillis(J)L{class};")));
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Sys(Call_::Option)]).or(wrong, &[]);
                code.add(&[Pop(1), Const(0), of, ReturnValue]).end()
            }
            "setsockoptTimeval" => {
                let (wrong, class) = (self.throws_errno("setsockopt"), "android/system/StructTimeval");
                let none = self.thrower("java/lang/NullPointerException", Some("null javaTimeval".into()));
                let millis = self.refer(call(VIRTUAL, class, "toMillis()J"));
                code.add(&[Local(4), If(self::If::Ne, label(0)), Call(none)]).mark(0).add(&self.number_in(1));
                code.add(&[Local(2), Local(3), Local(4), millis, Pop(1), Sys(Call_::SetOption)]).or(wrong, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            // The interface that goes with a group, by its number or its address.
            "setsockoptIpMreqn" => {
                let wrong = self.throws_errno("setsockopt");
                let by = self.interface_by_index();
                code.add(&self.number_in(1)).add(&option(options::GROUPS_BY)).add(&[
                    Local(4),
                    by,
                    Sys(Call_::SetOption),
                ]);
                code.or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "getsockoptInAddr" => {
                let wrong = self.throws_errno("getsockopt");
                let of = self.address_of();
                code.add(&self.number_in(1)).add(&[Local(2), Local(3), Sys(Call_::Option)]).or(wrong, &[]);
                code.add(&[Pop(1), SetLocal(4), Const(0), Const(0), Const(0xffff), Local(4), of, ReturnValue]).end()
            }
            // Linux's numbers for joining a group and leaving it.
            "setsockoptGroupReq" => {
                use crate::guest::calls::Change::{Join, Leave};
                let (wrong, class) = (self.throws_errno("setsockopt"), "android/system/StructGroupReq");
                let bytes = self.refer(call(VIRTUAL, INET, "getAddress()[B"));
                code.add(&[Local(4), self.get(class, "gr_group", &format!("L{INET};")), bytes, SetLocal(5)]);
                code.add(&self.number_in(1)).add(&[Local(5), Length, Const(4), IfTwo(self::If::Eq, label(0))]);
                let interface = [Local(4), self.get(class, "gr_interface", "I"), self.interface_by_index()];
                let changes = |code: &mut Code, [join, leave]: [Call_; 2], no: u32| {
                    code.add(&[Local(3), Const(42), IfTwo(self::If::Ne, label(no)), Sys(join), Goto(label(3))]);
                    code.mark(no).add(&[Sys(leave), Goto(label(3))]);
                };
                code.add(&crate::jvm::native::net::numbers_of_bytes(5, true)).add(&interface).add(&[Const(0); 4]);
                changes(&mut code, [Join, Leave].map(Call_::GroupOfSix), 1);
                code.mark(0).add(&crate::jvm::native::net::numbers_of_bytes(5, false)[3..]).add(&interface);
                code.add(&[Const(0)]);
                changes(&mut code, [Join, Leave].map(Call_::Group), 2);
                code.mark(3).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "inet_pton" => {
                let of = self.address_of();
                code.add(&[Local(2), Bionic(Libc::Parse), SetLocal(3), Local(3), If(self::If::Eq, label(0))]);
                code.add(&[Local(3), Const(4), GetElement(Element::Int), If(self::If::Eq, label(1))]);
                code.add(&[Local(1), Const(2), IfTwo(self::If::Ne, label(0)), Goto(label(2))]).mark(1);
                code.add(&[Local(1), Const(10), IfTwo(self::If::Ne, label(0))]).mark(2);
                for i in 0..4 {
                    code.add(&[Local(3), Const(i), GetElement(Element::Int)]);
                }
                code.add(&[of, ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "getnameinfo" => {
                let none = self.throws_search(name);
                let v4 = |code: &mut Code, j: &mut Jvm| {
                    let bytes = j.refer(call(VIRTUAL, INET, "getAddress()[B"));
                    code.add(&[Local(1), bytes, SetLocal(3), Local(3), Length, Const(4)]);
                    code.add(&[IfTwo(self::If::Eq, label(3))]).add(&crate::jvm::native::net::numbers_of_bytes(3, true));
                    code.add(&[Goto(label(4))])
                        .mark(3)
                        .add(&crate::jvm::native::net::numbers_of_bytes(3, false))
                        .mark(4);
                };
                // What is asked for is the address as text, or nothing is known.
                v4(&mut code, self);
                code.add(&[3, 2, 1, 0].map(|i| SetLocal(4 + i)));
                let all = [0, 1, 2, 3].map(|i| Local(4 + i));
                code.add(&[Local(2), Const(2), AND, If(self::If::Ne, label(0))]);
                let or = Do(Ty::Int, self::Do::Or);
                let itself = [Local(4), Local(5), or, Local(6), or, Local(7), Const(1), Do(Ty::Int, self::Do::Xor), or];
                code.add(&itself).add(&[If(self::If::Ne, label(5))]).add(&self.says("ip6-localhost")).mark(5).add(&all);
                code.add(&[Sys(Call_::NameOf), If(self::If::Lt, label(1)), SetLocal(3)]);
                code.add(&self.text_of(3)).add(&[ReturnValue]).mark(1);
                // Only a name would do.
                code.add(&[Local(2), Const(4), AND, If(self::If::Eq, label(0)), Const(8), Call(none)]).mark(0);
                let six = "java/net/Inet6Address";
                let (is, scope) = (self.refer(Ref::InstanceOf(six.into())), call(VIRTUAL, six, "getScopeId()I"));
                code.add(&all).add(&[Local(1), is, If(self::If::Eq, label(6)), Local(1), self.refer(scope)]);
                code.add(&[Goto(label(7))]).mark(6).add(&[Const(0)]).mark(7);
                code.add(&[Bionic(Libc::Address), ReturnValue]).end()
            }
            "android_getaddrinfo" => {
                let class = "android/system/StructAddrinfo";
                let (none, of) = (self.throws_search(name), self.address_of());
                let with_scope = self.address_with(true);
                let bytes = self.refer(call(VIRTUAL, TEXT, "getBytes()[B"));
                let array = self.refer(Ref::NewArray(format!("[L{INET};")));
                code.add(&[Local(1), Bionic(Libc::ParseScoped), SetLocal(4), Local(4), If(self::If::Eq, label(0))]);
                code.add(&[Const(1), array, Dup(1, 0), Const(0)]);
                for i in [0, 1, 2, 3, 5] {
                    code.add(&[Local(4), Const(i), GetElement(Element::Int)]);
                }
                code.add(&[with_scope, PutElement(Element::Reference), ReturnValue]).mark(0);
                // Only numbers were asked for.
                code.add(&[Local(2), self.get(class, "ai_flags", "I"), Const(4), AND, If(self::If::Eq, label(1))]);
                code.add(&[Const(8), Call(none)]).mark(1).add(&[Const(3), SetLocal(5)]);
                for (i, family, which) in [(2, 2, 1), (3, 10, 2)] {
                    code.add(&[Local(2), self.get(class, "ai_family", "I"), Const(family)]);
                    code.add(&[IfTwo(self::If::Ne, label(i)), Const(which), SetLocal(5)]).mark(i);
                }
                // The file of names comes before who else may know it.
                code.add(&[Local(1), Bionic(Libc::Hosts), SetLocal(4), Local(4), If(self::If::Eq, label(7))]);
                code.add(&[Const(2), Local(4), Const(4), GetElement(Element::Int), Do(Ty::Int, self::Do::Sub)]);
                code.add(&[Local(5), AND, If(self::If::Ne, label(8)), Const(7), Call(none)]).mark(8);
                code.add(&[Const(1), array, Dup(1, 0), Const(0)]);
                for i in 0..4 {
                    code.add(&[Local(4), Const(i), GetElement(Element::Int)]);
                }
                code.add(&[of, PutElement(Element::Reference), ReturnValue]).mark(7);
                code.add(&[Local(1), bytes, Local(5), Sys(Call_::LookUp), SetLocal(4), Local(4), Length, Const(1)]);
                code.add(&[IfTwo(self::If::Ne, label(4)), Const(7), Call(none)]).mark(4);
                code.add(&[Local(4), Length, Const(2), Do(Ty::Int, self::Do::Shr), array, SetLocal(5)]);
                code.add(&[Const(0), SetLocal(6), Const(1), SetLocal(7)]).mark(5);
                code.add(&[Local(6), Local(5), Length, IfTwo(self::If::Ge, label(6)), Local(5), Local(6)]);
                for _ in 0..4 {
                    code.add(&[Local(4), Local(7), GetElement(Element::Int), Inc(7, 1)]);
                }
                code.add(&[of, PutElement(Element::Reference), Inc(6, 1), Goto(label(5))]);
                code.mark(6).add(&[Local(5), ReturnValue]).end()
            }
            "if_indextoname" | "if_nametoindex" | "getifaddrs" => self.art_interfaces(name),
            _ => return None,
        })
    }

    /// Throws that a search for a name came to nothing, with the number of why.
    fn throws_search(&mut self, of: &str) -> u32 {
        let name = format!("what Android throws of a {of} that found nothing");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let class = "android/system/GaiException";
        let code = [self.refer(Ref::New(class.into())), Dup(1, 0), self.refer(Ref::Text(of.into())), Local(0)];
        let init = self.refer(call(SPECIAL, class, "<init>(Ljava/lang/String;I)V"));
        self.made(&name, 1, 1, [&code[..], &[init, Throw]].concat())
    }
}

/// What `getifaddrs` says of the two: up, broadcasting or looping back, running, and multicast.
const LOOPS: i64 = 0x10049;
const BROADCASTS: i64 = 0x11043;

/// The address that `lo` has.
const HERE: i64 = 0x7f00_0001;

impl Jvm {
    /// The machine's own addresses: an array as LookUp gives it, of IPv4 or IPv6.
    fn own_addresses(six: bool, to: u16) -> [Ins; 4] {
        [Sys(Call_::Host), Const(if six { 2 } else { 1 }), Sys(Call_::LookUp), SetLocal(to)]
    }

    /// The address of the interface whose number is on top, or 0.
    pub(super) fn interface_by_index(&mut self) -> Ins {
        let name = "the address of an interface on Android";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
        code.mark(0);
        code.add(&[Local(0), Const(1), IfTwo(self::If::Eq, label(1))]).add(&Self::own_addresses(false, 1));
        code.add(&[Local(1), Length, Const(1), IfTwo(self::If::Eq, label(1))]);
        code.add(&[Local(1), Const(4), GetElement(Element::Int), ReturnValue]).mark(1);
        let code = code.add(&[Const(HERE), ReturnValue]).end();
        Call(self.made(name, 1, 2, code))
    }

    /// Each machine has `lo` and `eth0`.
    fn art_interfaces(&mut self, name: &str) -> Vec<Ins> {
        let mut code = Code::new(&[]);
        let names = super::bionic::INTERFACES;
        if name == "if_indextoname" {
            for (n, name) in names {
                code.add(&[Local(1), Const(n), IfTwo(self::If::Ne, label(n as u32))]).add(&self.says(name));
                code.mark(n as u32);
            }
            return code.add(&[Const(0), ReturnValue]).end();
        }
        if name == "if_nametoindex" {
            let equals = self.refer(call(VIRTUAL, TEXT, "equals(Ljava/lang/Object;)Z"));
            for (n, name) in names {
                code.add(&[self.refer(Ref::Text(name.into())), Local(1), equals, If(self::If::Eq, label(n as u32))]);
                code.add(&[Const(n), ReturnValue]).mark(n as u32);
            }
            return code.add(&[Const(0), ReturnValue]).end();
        }
        // As the kernel tells them: first the cards, and then each address, those of IPv4 and those of IPv6. The library puts
        // each ahead of those before.
        let class = "android/system/StructIfaddrs";
        let ip = format!("L{INET};");
        let init = self.refer(call(SPECIAL, class, &format!("<init>(Ljava/lang/String;I{}[B)V", ip.repeat(3))));
        let (new, of) = (self.refer(Ref::New(class.into())), self.address_of());
        let array = self.refer(Ref::NewArray(format!("[L{class};")));
        code.add(&Self::own_addresses(false, 1)).add(&Self::own_addresses(true, 2));
        // Nobody's name has to have an address.
        code.add(&[Const(4), SetLocal(3)]);
        for (at, which) in [(1, 0), (2, 1)] {
            code.add(&[Local(at), Length, Const(1), IfTwo(self::If::Eq, label(which)), Inc(3, 1)]).mark(which);
        }
        code.add(&[Local(3), array, SetLocal(4), Local(3), Const(-1), Do(Ty::Int, self::Do::Add), SetLocal(5)]);
        let begins = |code: &mut Code, j: &mut Jvm, n: i64| {
            let (name, flags) = if n == 1 { ("lo", LOOPS) } else { ("eth0", BROADCASTS) };
            code.add(&[Local(4), Local(5), new, Dup(1, 0), j.refer(Ref::Text(name.into())), Const(flags)]);
        };
        let ends = [init, PutElement(Element::Reference), Inc(5, -1)];
        begins(&mut code, self, 1);
        code.add(&[Const(0), Const(0), Const(0), Const(0)]).add(&ends);
        // A card's number as a person may give it out: 02, and then the machine's address.
        code.add(&[Const(6), self.refer(Ref::NewArray("[B".into())), SetLocal(6), Local(6), Const(0), Const(2)]);
        code.add(&[PutElement(Element::Byte), Local(1), Length, Const(1), IfTwo(self::If::Eq, label(2))]);
        for i in 0..4 {
            code.add(&[Local(6), Const(2 + i), Local(1), Const(4), GetElement(Element::Int), Const(24 - 8 * i)]);
            code.add(&[Do(Ty::Int, self::Do::Shr), PutElement(Element::Byte)]);
        }
        code.mark(2);
        begins(&mut code, self, 2);
        code.add(&[Const(0), Const(0), Const(0), Local(6)]).add(&ends);
        let four = |code: &mut Code, number: &[Ins]| {
            code.add(&[Const(0), Const(0), Const(0xffff)]).add(number).add(&[of]);
        };
        begins(&mut code, self, 1);
        four(&mut code, &[Const(HERE)]);
        four(&mut code, &[Const(0xff00_0000u32 as i32 as i64)]);
        code.add(&[Const(0), Const(0)]).add(&ends);
        code.add(&[Local(1), Length, Const(1), IfTwo(self::If::Eq, label(3))]);
        begins(&mut code, self, 2);
        let own = [Local(1), Const(4), GetElement(Element::Int)];
        four(&mut code, &own);
        four(&mut code, &[Const(-256)]);
        four(&mut code, &[&own[..], &[Const(255), Do(Ty::Int, self::Do::Or)]].concat());
        code.add(&[Const(0)]).add(&ends).mark(3);
        begins(&mut code, self, 1);
        code.add(&[Const(0), Const(0), Const(0), Const(1), of, Const(-1), Const(-1), Const(-1), Const(-1), of]);
        code.add(&[Const(0), Const(0)]).add(&ends);
        code.add(&[Local(2), Length, Const(1), IfTwo(self::If::Eq, label(4))]);
        begins(&mut code, self, 2);
        for i in 1..=4 {
            code.add(&[Local(2), Const(i), GetElement(Element::Int)]);
        }
        code.add(&[of, Const(-1), Const(-1), Const(0), Const(0), of, Const(0), Const(0)]).add(&ends).mark(4);
        code.add(&[Local(4), ReturnValue]).end()
    }
}
