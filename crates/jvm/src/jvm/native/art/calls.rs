//! The rest of `libcore.io.Linux`: calls that few programs make. What the modelled kernel doesn't have stops by name.

use super::bionic::Bionic as Libc;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::{Sys as Call_, What};
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use Ins::{Sys, *};

const TEXT: &str = "java/lang/String";
const DESCRIPTOR: &str = "java/io/FileDescriptor";
const BUFFER: &str = "java/nio/ByteBuffer";
const NULL: &str = "java/lang/NullPointerException";
const AND: Ins = Do(Ty::Int, self::Do::And);
const ADD: Ins = Do(Ty::Int, self::Do::Add);
const SUB: Ins = Do(Ty::Int, self::Do::Sub);

// Linux's numbers of errors.
const EPERM: i64 = 1;
const ENOENT: i64 = 2;
const ESRCH: i64 = 3;
const EBADF: i64 = 9;
const ECHILD: i64 = 10;
const EACCES: i64 = 13;
const EFAULT: i64 = 14;
const ENODEV: i64 = 19;
const EINVAL: i64 = 22;
const ENOTTY: i64 = 25;
const ESPIPE: i64 = 29;
const ESOCKTNOSUPPORT: i64 = 94;
const EOPNOTSUPP: i64 = 95;

/// The kind of a file in its mode.
const KIND: i64 = 0o170000;
const PIPE: i64 = 0o010000;
const DIRECTORY: i64 = 0o040000;
const FILE: i64 = 0o100000;
const PAGE: i64 = 4096;

/// Who may do everything: all 41 rights that Linux has.
const ALL_RIGHTS: [i64; 2] = [-1, 0x1ff];

impl Jvm {
    /// Throws the error of this number.
    fn errno(&mut self, of: &str, number: i64) -> [Ins; 2] {
        [Const(-number), Call(self.throws_errno(of))]
    }

    /// The bytes of several parts in one array: `Object[]` of `byte[]` and direct buffers, where each begins, and how many.
    fn gathers(&mut self) -> Ins {
        let name = "the bytes of several parts on Android";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let (moves, bytes) = (self.moves_part(false), self.refer(Ref::NewArray("[B".into())));
        let mut code = Code::new(&[Const(0), SetLocal(3), Const(0), SetLocal(4)]);
        code.mark(0).add(&[Local(3), Local(2), Length, IfTwo(self::If::Ge, label(1)), Local(4), Local(2), Local(3)]);
        code.add(&[GetElement(Element::Int), ADD, SetLocal(4), Inc(3, 1), Goto(label(0))]).mark(1);
        code.add(&[Local(4), bytes, SetLocal(5), Const(0), SetLocal(3), Const(0), SetLocal(4)]).mark(2);
        code.add(&[Local(3), Local(0), Length, IfTwo(self::If::Ge, label(3))]);
        code.add(&[Local(0), Local(3), GetElement(Element::Reference), Local(1), Local(3), GetElement(Element::Int)]);
        code.add(&[Local(5), Local(4), Local(2), Local(3), GetElement(Element::Int), moves]);
        code.add(&[Local(4), Local(2), Local(3), GetElement(Element::Int), ADD, SetLocal(4), Inc(3, 1)]);
        let code = code.add(&[Goto(label(2))]).mark(3).add(&[Local(5), ReturnValue]).end();
        Call(self.made(name, 3, 6, code))
    }

    /// The same the other way: so many bytes of the array in the fourth place, as far as they go.
    fn scatters(&mut self) -> Ins {
        let name = "bytes into several parts on Android";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let moves = self.moves_part(true);
        let mut code = Code::new(&[Const(0), SetLocal(5), Const(0), SetLocal(6)]);
        code.mark(0).add(&[Local(5), Local(0), Length, IfTwo(self::If::Ge, label(1)), Local(2), Local(5)]);
        code.add(&[GetElement(Element::Int), SetLocal(7), Local(7), Local(4), Local(6), SUB]);
        code.add(&[IfTwo(self::If::Le, label(2)), Local(4), Local(6), SUB, SetLocal(7)]).mark(2);
        code.add(&[Local(0), Local(5), GetElement(Element::Reference), Local(1), Local(5), GetElement(Element::Int)]);
        code.add(&[Local(3), Local(6), Local(7), moves, Local(6), Local(7), ADD, SetLocal(6), Inc(5, 1)]);
        let code = code.add(&[Goto(label(0))]).mark(1).add(&[Return]).end();
        Call(self.made(name, 5, 8, code))
    }

    /// Between a part with a place in it and a `byte[]` with a place in it, so many: to the part, or from it.
    fn moves_part(&mut self, to_part: bool) -> Ins {
        let name = format!("one part's bytes on Android, {to_part}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let is_array = self.refer(Ref::InstanceOf("[B".into()));
        let copy = "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V";
        let copy = self.refer(call(STATICALLY, "java/lang/System", copy));
        let twin = self.refer(call(VIRTUAL, BUFFER, &format!("duplicate()L{BUFFER};")));
        let all = self.refer(call(VIRTUAL, "java/nio/Buffer", "clear()Ljava/nio/Buffer;"));
        let place = self.refer(call(VIRTUAL, "java/nio/Buffer", "position(I)Ljava/nio/Buffer;"));
        let way = if to_part { "put" } else { "get" };
        let moves = self.refer(call(VIRTUAL, BUFFER, &format!("{way}([BII)L{BUFFER};")));
        let is_buffer = self.refer(Ref::Cast(BUFFER.into()));
        let none = self.thrower(NULL, None);
        let mut code = Code::new(&[Local(0), If(self::If::Ne, label(2)), Call(none)]);
        code.mark(2).add(&[Local(0), is_array, If(self::If::Eq, label(0))]);
        let order = if to_part { [2, 3, 0, 1, 4] } else { [0, 1, 2, 3, 4] };
        code.add(&order.map(Local)).add(&[copy, Return]).mark(0);
        code.add(&[Local(0), is_buffer, twin, SetLocal(0), Local(0), all, Pop(1), Local(0), Local(1), place, Pop(1)]);
        let code = code.add(&[Local(0), Local(2), Local(3), Local(4), moves, Pop(1), Return]).end();
        Call(self.made(&name, 5, 5, code))
    }

    /// Goes to the label if the interface whose name is in this local is none of the machine's. Otherwise its number is in
    /// the other local.
    fn card(&mut self, code: &mut Code, name: u16, to: u16, none: u32) {
        let index = self.as_elsewhere("libcore/io/Linux", "if_nametoindex(Ljava/lang/String;)I", 2);
        let null = self.thrower(NULL, None);
        code.add(&[Local(name), If(self::If::Ne, label(60)), Call(null)]).mark(60);
        code.add(&[Local(0), Local(name), index, SetLocal(to), Local(to), If(self::If::Eq, none)]);
    }

    pub(super) fn art_calls(&mut self, name: &str) -> Option<Vec<Ins>> {
        let wrong = self.throws_errno(match name {
            "getpwnam" | "getpwuid" => return Some(self.art_users(name)),
            "ioctlFlags" | "ioctlMTU" | "ioctlInetAddress" | "ioctlRet" => "ioctl",
            "getsockoptUcred" => "getsockopt",
            "setsockoptIfreq" => "setsockopt",
            _ => name,
        });
        let mut code = Code::new(&[]);
        let long = |n: u16| [LocalWide(n), ConstWide(0), Compare(Ty::Long, 0)];
        Some(match name {
            // Who a number belongs to. The real one ends the program where two close the same.
            "android_fdsan_exchange_owner_tag" => code
                .add(&self.number_in(1))
                .add(&[LocalWide(2), LocalWide(4), Bionic(Libc::ExchangeOwner), Return])
                .end(),
            "android_fdsan_get_owner_tag" => code.add(&self.number_in(1)).add(&[Bionic(Libc::Owner), ReturnWide]).end(),
            "android_fdsan_get_tag_type" => {
                code.add(&[LocalWide(1), Const(56), Do(Ty::Long, self::Do::Ushr), Pop(1)]);
                code.add(&[Bionic(Libc::KindOfOwner), ReturnValue]).end()
            }
            "capget" => {
                let class = "android/system/StructCapUserData";
                let none = self.thrower(NULL, Some("header is null".into()));
                let init = self.refer(call(SPECIAL, class, "<init>(III)V"));
                code.add(&[Local(1), If(self::If::Ne, label(0)), Call(none)]).mark(0);
                code.add(&[Const(2), self.refer(Ref::NewArray(format!("[L{class};")))]);
                for (i, has) in (0..).zip(ALL_RIGHTS) {
                    code.add(&[Dup(1, 0), Const(i), self.refer(Ref::New(class.into())), Dup(1, 0)]);
                    code.add(&[Const(has), Const(has), Const(0), init, PutElement(Element::Reference)]);
                }
                code.add(&[ReturnValue]).end()
            }
            // Simple: nothing here asks for a right, so it may keep them.
            "capset" => vec![Return],
            // No library of the system's has an address here.
            "dladdr" => vec![Const(0), ReturnValue],
            "execv" | "execve" => {
                let null = self.thrower(NULL, None);
                code.add(&self.path(1)).add(&[Const(1), Sys(Call_::May)]).or(wrong, &[]).add(&[Pop(1)]);
                code.add(&self.path(1)).add(&[Sys(Call_::Stat { path: true })]).or(wrong, &[]);
                code.add(&[Pop(1), Const(KIND), AND, Const(DIRECTORY), IfTwo(self::If::Ne, label(0))]);
                code.add(&self.errno(name, EACCES)).mark(0);
                code.add(&[Local(2), If(self::If::Ne, label(1)), Call(null)]).mark(1);
                code.add(&[self.unmodelled("another program in the same process (execve)")]).end()
            }
            // Simple: whoever the script starts leads a group of its own, and what it starts belongs to that.
            "getpgid" => {
                code.add(&[Local(1), If(self::If::Ne, label(0)), Sys(Call_::Me), SetLocal(1)]).mark(0);
                code.add(&[Local(1), Sys(Call_::Since), If(self::If::Ge, label(1))]).add(&self.errno(name, ESRCH));
                code.mark(1).add(&[Local(1), Sys(Call_::Parent), SetLocal(2), Local(2), If(self::If::Le, label(2))]);
                code.add(&[Local(2), SetLocal(1), Goto(label(1))]).mark(2).add(&[Local(1), ReturnValue]).end()
            }
            "setpgid" => {
                code.add(&[Local(1), If(self::If::Eq, label(0)), Local(1), Sys(Call_::Since)]);
                code.add(&[If(self::If::Ge, label(0))]).add(&self.errno(name, ESRCH)).mark(0);
                code.add(&[self.unmodelled("groups of processes (setpgid)")]).end()
            }
            "setsid" => {
                code.add(&[Sys(Call_::Me), Sys(Call_::Parent), If(self::If::Gt, label(0))]);
                code.add(&self.errno(name, EPERM)).mark(0);
                code.add(&[self.unmodelled("groups of processes (setsid)")]).end()
            }
            "getsockoptUcred" => {
                let class = "android/system/StructUcred";
                let init = self.refer(call(SPECIAL, class, "<init>(III)V"));
                code.add(&[Local(2), Const(1), IfTwo(self::If::Ne, label(0)), Local(3), Const(17)]);
                code.add(&[IfTwo(self::If::Eq, label(1))]).mark(0);
                code.add(&[self.unmodelled("another option than SO_PEERCRED as a StructUcred")]).mark(1);
                code.add(&self.number_in(1)).add(&[Sys(Call_::Partner)]).or(wrong, &[]).add(&[SetLocal(4)]);
                code.add(&[self.refer(Ref::New(class.into())), Dup(1, 0), Local(4), Local(4)]);
                code.add(&[If(self::If::Ne, label(2)), Const(-1), Const(-1), Goto(label(3))]).mark(2);
                code.add(&[Const(0), Const(0)]).mark(3).add(&[init, ReturnValue]).end()
            }
            "getxattr" => {
                code.add(&self.path(1)).add(&self.path(2)).add(&[Sys(Call_::AttributeAt)]).or(wrong, &[]);
                code.add(&[Pop(1), ReturnValue]).end()
            }
            "setxattr" => {
                let null = self.thrower(NULL, None);
                code.add(&self.path(1)).add(&self.path(2));
                code.add(&[Local(3), If(self::If::Ne, label(0)), Call(null)]).mark(0);
                code.add(&[Local(4), Const(!3), AND, If(self::If::Eq, label(1))])
                    .add(&self.errno(name, EINVAL))
                    .mark(1);
                code.add(&[Local(3), Local(4), Sys(Call_::SetAttributeAt)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "removexattr" => {
                code.add(&self.path(1)).add(&self.path(2)).add(&[Sys(Call_::RemoveAttributeAt)]).or(wrong, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            // Where there is none the list has one empty text.
            "listxattr" => {
                let split = self.refer(call(VIRTUAL, TEXT, "split(Ljava/lang/String;)[Ljava/lang/String;"));
                code.add(&self.path(1)).add(&[Sys(Call_::AttributeNamesAt)]).or(wrong, &[]).add(&[Pop(1), SetLocal(2)]);
                code.add(&self.text_of(2)).add(&[self.refer(Ref::Text("\0".into())), split, ReturnValue]).end()
            }
            "ioctlFlags" | "ioctlMTU" => {
                self.card(&mut code, 2, 3, label(0));
                let of = if name == "ioctlMTU" { [65536, 1500] } else { [0x49, 0x1043] };
                code.add(&[Local(3), Const(1), IfTwo(self::If::Ne, label(1)), Const(of[0]), ReturnValue]).mark(1);
                code.add(&[Const(of[1]), ReturnValue]).mark(0).add(&self.errno("ioctl", ENODEV)).end()
            }
            "ioctlInetAddress" => {
                const ADDRESS: i64 = 0x8915;
                let other = self.unmodelled("this command of ioctl for an address on Android");
                code.add(&[Local(2), Const(ADDRESS), IfTwo(self::If::Eq, label(1)), other]).mark(1);
                self.card(&mut code, 3, 4, label(0));
                let (by, of) = (self.interface_by_index(), self.address_of());
                code.add(&[Const(0), Const(0), Const(0xffff), Local(4), by, of, ReturnValue]).mark(0);
                code.add(&self.errno("ioctl", ENODEV)).end()
            }
            "ioctlRet" | "tcdrain" | "tcsendbreak" => {
                let of = if name == "ioctlRet" { "ioctl" } else { name };
                code.add(&self.number_in(1)).add(&[Sys(Call_::IsTerminal), If(self::If::Gt, label(0))]);
                code.add(&self.errno(of, ENOTTY)).mark(0);
                match name {
                    "ioctlRet" => code.add(&[self.unmodelled("this command of ioctl for a terminal on Android")]),
                    _ => code.add(&[Return]),
                };
                code.end()
            }
            // To these the kernel needn't listen. What changes the memory isn't modelled.
            "madvise" => {
                code.add(&[LocalWide(1), ConstWide(PAGE - 1), Do(Ty::Long, self::Do::And), ConstWide(0)]);
                code.add(&[Compare(Ty::Long, 0), If(self::If::Eq, label(0))]).add(&self.errno(name, EINVAL)).mark(0);
                for (i, (from, to)) in (1..).zip([(0, 3), (12, 17)]) {
                    code.add(&[Local(5), Const(from), IfTwo(self::If::Lt, label(i)), Local(5), Const(to)]);
                    code.add(&[IfTwo(self::If::Gt, label(i)), Return]).mark(i);
                }
                code.add(&[Local(5), Const(25), IfTwo(self::If::Le, label(9))]).add(&self.errno(name, EINVAL)).mark(9);
                code.add(&[self.unmodelled("this advice of madvise")]).end()
            }
            "mincore" => vec![self.unmodelled("which pages are in memory (mincore)")],
            "memfd_create" => {
                const KNOWN: i64 = 1 | 2 | 8 | 16;
                code.add(&self.path(1)).add(&[Pop(1), Local(2), Const(!KNOWN), AND, If(self::If::Eq, label(0))]);
                code.add(&self.errno(name, EINVAL)).mark(0);
                code.add(&[Sys(Call_::Make(What::Memory))])
                    .or(wrong, &[])
                    .add(&[self.descriptor_of(), ReturnValue])
                    .end()
            }
            "mkfifo" => {
                // A directory has the same errors.
                code.add(&self.path(1)).add(&[Local(2), Sys(Call_::MakeDirectory)]).or(wrong, &[]);
                code.add(&[self.unmodelled("a pipe with a name")]).end()
            }
            // Simple: two calls of the kernel's.
            "posix_fallocate" => {
                code.add(&long(2)).add(&[If(self::If::Lt, label(0))]).add(&long(4));
                code.add(&[If(self::If::Gt, label(1))]).mark(0).add(&self.errno(name, EINVAL)).mark(1);
                code.add(&self.number_in(1)).add(&[Sys(Call_::Stat { path: false })]).or(wrong, &[]);
                code.add(&[Pop(1), Const(KIND), AND, Const(FILE), IfTwo(self::If::Eq, label(4))]);
                code.add(&self.errno(name, ENODEV)).mark(4).add(&[Pop(2), SetLocal(6), Const(0), SetLocal(7), Pop(1)]);
                code.add(&[LocalWide(2), LocalWide(4), Do(Ty::Long, self::Do::Add), SetLocalWide(8), LocalWide(8)]);
                code.add(&[LocalWide(6), Compare(Ty::Long, 0), If(self::If::Gt, label(2)), LocalWide(6)]);
                code.add(&[SetLocalWide(8)]).mark(2).add(&self.number_in(1)).add(&[LocalWide(8), Pop(1)]);
                code.add(&[Sys(Call_::Resize), SetLocal(10), Local(10), Const(-EINVAL), IfTwo(self::If::Ne, label(3))]);
                // It can't be written by this number.
                code.add(&[Const(-EBADF), SetLocal(10)]).mark(3);
                code.add(&[Local(10)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            "prctl" => {
                // Whether it may be dumped; its name; seccomp; whether it has a right; and whether it may get new ones.
                for (i, (option, is)) in (0..).zip([(3, 1), (21, 0), (39, 0)]) {
                    code.add(&[Local(1), Const(option), IfTwo(self::If::Ne, label(i)), Const(is), ReturnValue]).mark(i);
                }
                code.add(&[Local(1), Const(4), IfTwo(self::If::Ne, label(4)), LocalWide(2), ConstWide(1)]);
                code.add(&[Compare(Ty::Long, 0), If(self::If::Gt, label(5)), Const(0), ReturnValue]).mark(4);
                code.add(&[Local(1), Const(23), IfTwo(self::If::Ne, label(6)), LocalWide(2), ConstWide(40)]);
                code.add(&[Compare(Ty::Long, 0), If(self::If::Gt, label(5)), Const(1), ReturnValue]).mark(6);
                code.add(&[Local(1), Const(16), IfTwo(self::If::Ne, label(7))]).add(&long(2));
                code.add(&[If(self::If::Ne, label(8))]).add(&self.errno(name, EFAULT)).mark(7);
                code.add(&[Local(1), Const(100), IfTwo(self::If::Le, label(8))]).mark(5).add(&self.errno(name, EINVAL));
                code.mark(8).add(&[self.unmodelled("this option of prctl")]).end()
            }
            "readv" | "writev" => {
                let (reads, gathers, scatters) = (name == "readv", self.gathers(), self.scatters());
                let wrong = self.throws_closed(name, false);
                let parts = [Local(2), Local(3), Local(4)];
                code.add(&parts).add(&[gathers, SetLocal(5)]).add(&self.number_in(1));
                code.add(&[Local(5), Const(0), Local(5), Length]);
                let call = if reads { Call_::Read { at: false } } else { Call_::Write { at: false } };
                code.add(&[Sys(call)]).or(wrong, &[]).add(&[SetLocal(6)]);
                if reads {
                    code.add(&parts).add(&[Local(5), Local(6), scatters]);
                }
                code.add(&[Local(6), ReturnValue]).end()
            }
            "sendfile" => self.art_sendfile(wrong),
            "splice" => self.art_splice(wrong),
            "recvmsg" | "recvmsgNoThrow" | "sendmsg" => self.art_messages(name),
            // Root stays root; whoever becomes another user has other rights.
            "setuid" | "seteuid" | "setgid" | "setegid" | "setreuid" | "setregid" => {
                let many = if name.starts_with("setre") { 2 } else { 1 };
                for i in 1..=many {
                    code.add(&[Local(i), If(self::If::Eq, label(i as u32)), Local(i), Const(-1)]);
                    code.add(&[IfTwo(self::If::Ne, label(9))]);
                    if many == 1 {
                        code.add(&self.errno(name, EINVAL));
                    }
                    code.mark(i as u32);
                }
                code.add(&[Return]).mark(9).add(&[self.unmodelled("another user or group of a process")]).end()
            }
            "setenv" | "unsetenv" => {
                let null = self.thrower(NULL, None);
                let (concat, length) = ("concat(Ljava/lang/String;)Ljava/lang/String;", "length()I");
                let [concat, length] = [concat, length].map(|m| self.refer(call(VIRTUAL, TEXT, m)));
                code.add(&[Local(1), If(self::If::Ne, label(0))]).mark(1).add(&[Call(null)]).mark(0);
                if name == "setenv" {
                    code.add(&[Local(2), If(self::If::Eq, label(1)), Local(1), length, Local(3), Local(1)]);
                    code.add(&[self.refer(Ref::Text("=".into())), concat, Local(2), concat]);
                } else {
                    code.add(&[Const(-1), Const(1), Local(1)]);
                }
                code.add(&[Bionic(Libc::SetVariable)]).or(wrong, &[]).add(&[Pop(1), Return]).end()
            }
            // Simple: what the machine sends goes where the addresses say.
            "setsockoptIfreq" => {
                self.card(&mut code, 4, 5, label(0));
                code.add(&[self.unmodelled("a socket for one interface alone")]).mark(0);
                code.add(&self.errno("setsockopt", ENODEV)).end()
            }
            "socketpair" => {
                for (i, n) in [(4, 1), (5, 2)] {
                    let null = self.thrower(NULL, Some(format!("null fd{n}")));
                    code.add(&[Local(i), If(self::If::Ne, label(n)), Call(null)]).mark(n);
                }
                code.add(&[Local(1), Const(1), IfTwo(self::If::Eq, label(3))])
                    .add(&self.errno(name, EOPNOTSUPP))
                    .mark(3);
                code.add(&[Local(2), Const(!0x8080f), AND, If(self::If::Eq, label(4))]).add(&self.errno(name, EINVAL));
                code.mark(4).add(&[Local(2), Const(0xf), AND, SetLocal(6)]);
                code.add(&[Local(6), Const(1), IfTwo(self::If::Eq, label(5))]);
                for (i, kind) in [(8, 2), (9, 5)] {
                    code.add(&[Local(6), Const(kind), IfTwo(self::If::Ne, label(i))]);
                    code.add(&[self.unmodelled("two connected sockets of messages")]).mark(i);
                }
                code.add(&self.errno(name, ESOCKTNOSUPPORT)).mark(5);
                code.add(&[Sys(Call_::Make(What::Pair))]).or(wrong, &[]).add(&[SetLocal(7), SetLocal(8)]);
                code.add(&[Local(2), Const(0x800), AND, If(self::If::Eq, label(6))]);
                for n in [7, 8] {
                    code.add(&[Local(n), Const(0), Sys(Call_::Waits)]).or(wrong, &[]).add(&[Pop(1)]);
                }
                let put = self.put(DESCRIPTOR, "descriptor", "I");
                code.mark(6).add(&[Local(4), Local(7), put, Local(5), Local(8), put, Return]).end()
            }
            "nativeUmaskImpl" => vec![Local(0), Sys(Call_::Umask), ReturnValue],
            "waitpid" => self.art_waitpid(wrong),
            _ => return None,
        })
    }

    /// A user by its name or its number. Android's C library knows those of the system, and makes up a name for each app.
    fn art_users(&mut self, name: &str) -> Vec<Ins> {
        let mut code = Code::new(&[]);
        let of = format!("{name}_r");
        if name == "getpwnam" {
            let null = self.thrower(NULL, None);
            code.add(&[Local(1), If(self::If::Ne, label(0)), Call(null)]).mark(0);
            code.add(&[Local(1), Bionic(Libc::NumberOfUser), SetLocal(1), Local(1), Const(-1)]);
            code.add(&[IfTwo(self::If::Ne, label(1))]).add(&self.errno(&of, ENOENT)).mark(1);
        }
        code.add(&[Local(1), Bionic(Libc::User), SetLocal(2), Local(2), If(self::If::Ne, label(2))]);
        code.add(&self.errno(&of, ENOENT)).mark(2);
        let class = "android/system/StructPasswd";
        code.add(&[self.refer(Ref::New(class.into())), Dup(1, 0), Local(2), Local(1), Local(1), Local(1)]);
        code.add(&[Const(100_000), Do(Ty::Int, self::Do::Rem), Const(10_000), IfTwo(self::If::Ge, label(3))]);
        code.add(&[self.refer(Ref::Text("/".into())), Goto(label(4))]).mark(3);
        code.add(&[self.refer(Ref::Text("/data".into()))]).mark(4).add(&[self.refer(Ref::Text("/bin/sh".into()))]);
        let d = "<init>(Ljava/lang/String;IILjava/lang/String;Ljava/lang/String;)V";
        code.add(&[self.refer(call(SPECIAL, class, d)), ReturnValue]).end()
    }

    /// To 1, from 2, from where or null 3, how many 4. Simple: the kernel's one call is a read and a write here.
    fn art_sendfile(&mut self, wrong: u32) -> Vec<Ins> {
        const REF: &str = "android/system/Int64Ref";
        let (get, put) = (self.get(REF, "value", "J"), self.put(REF, "value", "J"));
        let bytes = self.refer(Ref::NewArray("[B".into()));
        let mut code = Code::new(&[]);
        // How long it is: no more is ever to be had at once.
        code.add(&self.number_in(2)).add(&[Sys(Call_::Stat { path: false })]).or(wrong, &[]);
        code.add(&[Pop(1), Const(KIND), AND, Const(FILE), IfTwo(self::If::Eq, label(0))]);
        code.add(&self.errno("sendfile", EINVAL)).mark(0);
        code.add(&[Pop(2), SetLocal(6), Const(0), SetLocal(7), Pop(1)]);
        code.add(&[LocalWide(4), LocalWide(6), Compare(Ty::Long, 0), If(self::If::Gt, label(1))]);
        code.add(&[LocalWide(4), SetLocalWide(6)]).mark(1);
        code.add(&[LocalWide(6), ConstWide(0), Compare(Ty::Long, 0), If(self::If::Ge, label(2))]);
        code.add(&self.errno("sendfile", EINVAL)).mark(2);
        code.add(&[LocalWide(6), Convert(Ty::Long, Ty::Int), bytes, SetLocal(8)]);
        code.add(&self.number_in(2)).add(&[Local(8), Const(0), Local(8), Length]);
        code.add(&[Local(3), If(self::If::Eq, label(3)), Local(3), get, Pop(1), Sys(Call_::Read { at: true })]);
        code.add(&[Goto(label(4))]).mark(3).add(&[Sys(Call_::Read { at: false })]).mark(4).or(wrong, &[]);
        code.add(&[SetLocal(9)]).add(&self.number_in(1)).add(&[Local(8), Const(0), Local(9)]);
        code.add(&[Sys(Call_::Write { at: false }), SetLocal(10), Local(3), If(self::If::Eq, label(5))]);
        code.add(&[Local(10), If(self::If::Lt, label(6)), Local(3), Dup(1, 0), get, Local(10)]);
        code.add(&[Convert(Ty::Int, Ty::Long), Do(Ty::Long, self::Do::Add), put, Goto(label(6))]).mark(5);
        // What it couldn't write it hasn't read.
        code.add(&[Local(10), SetLocal(11), Local(11), If(self::If::Ge, label(7)), Const(0), SetLocal(11)]).mark(7);
        code.add(&[Local(11), Local(9), IfTwo(self::If::Eq, label(6))]).add(&self.number_in(2));
        code.add(&[Local(11), Local(9), SUB, Const(1), Sys(Call_::Seek)]).or(wrong, &[]).add(&[Pop(1)]).mark(6);
        code.add(&[Local(10)]).or(wrong, &[]).add(&[Convert(Ty::Int, Ty::Long), ReturnWide]).end()
    }

    /// From 1 at 2, to 3 at 4, how many 5, and flags 7: one of the two is a pipe. Simple: as with `sendfile`.
    fn art_splice(&mut self, wrong: u32) -> Vec<Ins> {
        const REF: &str = "android/system/Int64Ref";
        let (get, put) = (self.get(REF, "value", "J"), self.put(REF, "value", "J"));
        let bytes = self.refer(Ref::NewArray("[B".into()));
        let mut code = Code::new(&[]);
        code.add(&[Local(7), Const(2), AND, If(self::If::Eq, label(0))]);
        code.add(&[self.unmodelled("splice that doesn't wait")]).mark(0);
        for (of, place, is) in [(1, 2, 8), (3, 4, 9)] {
            let on = label(of as u32);
            code.add(&self.number_in(of)).add(&[Sys(Call_::Stat { path: false })]).or(wrong, &[]);
            code.add(&[Pop(1), Const(KIND), AND, SetLocal(is), Pop(4), Local(is), Const(PIPE)]);
            code.add(&[IfTwo(self::If::Ne, on), Local(place), If(self::If::Eq, on)]).add(&self.errno("splice", ESPIPE));
            code.mark(of as u32);
        }
        for is in [8, 9] {
            code.add(&[Local(is), Const(PIPE), IfTwo(self::If::Eq, label(4))]);
        }
        code.add(&self.errno("splice", EINVAL)).mark(4);
        // A pipe has room for so many.
        const ROOM: i64 = 65536;
        code.add(&[LocalWide(5), ConstWide(ROOM), Compare(Ty::Long, 0), If(self::If::Le, label(5)), ConstWide(ROOM)]);
        code.add(&[SetLocalWide(5)]).mark(5).add(&[LocalWide(5), Convert(Ty::Long, Ty::Int), bytes, SetLocal(10)]);
        let steps = |code: &mut Code, number: [Ins; 2], place: u16, count: &[Ins], writes: bool, at: u32| {
            let call = |at| Sys(if writes { Call_::Write { at } } else { Call_::Read { at } });
            code.add(&number).add(&[Local(10), Const(0)]).add(count).add(&[Local(place), If(self::If::Eq, label(at))]);
            code.add(&[Local(place), get, Pop(1), call(true), Goto(label(at + 1))]).mark(at).add(&[call(false)]);
            code.mark(at + 1).or(wrong, &[]).add(&[SetLocal(if writes { 12 } else { 11 })]);
            code.add(&[Local(place), If(self::If::Eq, label(at + 2)), Local(place), Dup(1, 0), get]);
            code.add(&[
                Local(if writes { 12 } else { 11 }),
                Convert(Ty::Int, Ty::Long),
                Do(Ty::Long, self::Do::Add),
                put,
            ]);
            code.mark(at + 2);
        };
        let (from, to) = (self.number_in(1), self.number_in(3));
        steps(&mut code, from, 2, &[Local(10), Length], false, 10);
        steps(&mut code, to, 4, &[Local(11)], true, 20);
        code.add(&[Local(12), Convert(Ty::Int, Ty::Long), ReturnWide]).end()
    }

    /// The number of a child, where its status goes, and options: 1 if it isn't to wait.
    fn art_waitpid(&mut self, wrong: u32) -> Vec<Ins> {
        const KNOWN: i64 = 1 | 2 | 8 | 0xe000_0000u32 as i32 as i64;
        let put = self.put("android/system/Int32Ref", "value", "I");
        let mut code = Code::new(&[Local(3), Const(!KNOWN), AND, If(self::If::Eq, label(0))]);
        code.add(&self.errno("waitpid", EINVAL)).mark(0).add(&[Local(1), If(self::If::Gt, label(4))]);
        // Any child: is there one at all?
        code.add(&[Sys(Call_::Processes), SetLocal(4)]).mark(1).add(&[Local(4), If(self::If::Le, label(3)), Local(4)]);
        code.add(&[Sys(Call_::Parent), Sys(Call_::Me), IfTwo(self::If::Ne, label(2))]);
        code.add(&[self.unmodelled("waitpid for any child")]).mark(2).add(&[Inc(4, -1), Goto(label(1))]).mark(3);
        code.add(&self.errno("waitpid", ECHILD)).mark(4);
        code.add(&[Local(1), Sys(Call_::Parent), Sys(Call_::Me), IfTwo(self::If::Ne, label(3))]);
        code.add(&[Local(3), Const(1), AND, If(self::If::Eq, label(5)), Local(1)]);
        // One that has ended has no command line any more.
        code.add(&[Sys(Call_::CommandLine), Length, If(self::If::Eq, label(5)), Const(0), ReturnValue]).mark(5);
        code.add(&[Local(1), Const(1), Sys(Call_::WaitFor)]).or(wrong, &[]).add(&[SetLocal(4)]);
        code.add(&[Local(2), If(self::If::Eq, label(6)), Local(2)]);
        // Simple: who ends with more than 128 by itself looks like one that a signal has ended.
        code.add(&[Local(4), Const(128), IfTwo(self::If::Le, label(7)), Local(4), Const(128), SUB, Goto(label(8))]);
        code.mark(7).add(&[Local(4), Const(8), Do(Ty::Int, self::Do::Shl)]).mark(8).add(&[put]).mark(6);
        code.add(&[Local(1), ReturnValue]).end()
    }

    /// A StructMsghdr in 2, flags in 3. As the library has it, each buffer is meant from its very beginning, for as many
    /// bytes as it has left. Simple: nothing goes beside the bytes.
    fn art_messages(&mut self, name: &str) -> Vec<Ins> {
        const MESSAGE: &str = "android/system/StructMsghdr";
        let sends = name == "sendmsg";
        let of_buffer = |j: &mut Jvm, m: &str| j.refer(call(VIRTUAL, BUFFER, m));
        let (direct, array) = (of_buffer(self, "isDirect()Z"), of_buffer(self, "array()[B"));
        let left = self.refer(call(VIRTUAL, "java/nio/Buffer", "remaining()I"));
        let [ints, objects] = ["[I", "[Ljava/lang/Object;"].map(|c| self.refer(Ref::NewArray(c.into())));
        let null = self.thrower(NULL, Some("null structMsghdr".into()));
        let parts = self.get(MESSAGE, "msg_iov", &format!("[L{BUFFER};"));
        let beside = self.get(MESSAGE, "msg_control", "[Landroid/system/StructCmsghdr;");
        let who = self.get(MESSAGE, "msg_name", "Ljava/net/SocketAddress;");
        let mut code = Code::new(&[Local(2), If(self::If::Ne, label(0)), Call(null)]);
        code.mark(0).add(&[Local(2), beside, If(self::If::Eq, label(1)), Local(2), beside, Length]);
        code.add(&[If(self::If::Eq, label(1)), self.unmodelled("what goes beside a message's bytes")]).mark(1);
        code.add(&[Local(2), parts, SetLocal(7), Local(7), Length, objects, SetLocal(4), Local(7), Length, ints]);
        code.add(&[SetLocal(5), Local(7), Length, ints, SetLocal(6), Const(0), SetLocal(8)]).mark(2);
        code.add(&[Local(8), Local(7), Length, IfTwo(self::If::Ge, label(5))]);
        let buffer = [Local(7), Local(8), GetElement(Element::Reference)];
        code.add(&[Local(6), Local(8)]).add(&buffer).add(&[left, PutElement(Element::Int), Local(4), Local(8)]);
        code.add(&buffer).add(&[direct, If(self::If::Eq, label(3))]).add(&buffer).add(&[Goto(label(4))]).mark(3);
        code.add(&buffer).add(&[array]).mark(4).add(&[PutElement(Element::Reference), Inc(8, 1), Goto(label(2))]);
        code.mark(5).add(&[Local(4), Local(5), Local(6), self.gathers(), SetLocal(9), Local(2), who, SetLocal(10)]);
        if sends {
            let wrong = self.throws_closed(name, true);
            code.add(&[Local(10), If(self::If::Ne, label(7))]).add(&self.number_in(1));
            code.add(&[Local(9), Const(0), Local(9), Length]).add(&[Const(0); 4]).add(&[Const(-1), Local(3)]);
            code.add(&[Sys(Call_::SendTo)]).or(wrong, &[]).add(&[ReturnValue]).mark(7);
            self.parts_of_address(&mut code, 10, 11);
            code.add(&self.number_in(1)).add(&[Local(9), Const(0), Local(9), Length]);
            self.numbers(&mut code, 1, 11, 13);
            return code.add(&[Local(12), Local(3), Sys(Call_::SendTo)]).or(wrong, &[]).add(&[ReturnValue]).end();
        }
        code.add(&self.number_in(1)).add(&[Local(9), Const(0), Local(9), Length, Local(3), Sys(Call_::ReceiveAs)]);
        code.add(&[SetLocal(11), Local(11), If(self::If::Ge, label(6))]);
        if name == "recvmsg" {
            code.add(&[Local(11), Call(self.throws_closed(name, true))]).mark(6);
        } else {
            code.add(&[Local(11), ReturnValue]).mark(6);
        }
        code.add(&[SetLocal(12)]).add(&[3, 2, 1, 0].map(|i| SetLocal(13 + i))).add(&[SetLocal(17)]);
        code.add(&[Local(10), If(self::If::Eq, label(8)), Local(12), If(self::If::Ne, label(7))]);
        let (class, says) = match name {
            "recvmsg" => ("java/net/SocketException", "unknown socket address type"),
            _ => ("java/lang/IllegalArgumentException", "sockaddrToInetAddress unsupported family: 0"),
        };
        code.add(&[Call(self.thrower(class, Some(says.into())))]).mark(7);
        self.fills_address(&mut code, 10, 13);
        code.mark(8).add(&[Local(4), Local(5), Local(6), Local(9), Local(11), self.scatters(), Local(11)]);
        code.add(&[ReturnValue]).end()
    }
}
