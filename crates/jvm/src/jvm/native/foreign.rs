//! Calls of C functions by `java.lang.foreign`. The JDK has a linker written in Java for processors that HotSpot has none of its
//! own for (`jdk.internal.foreign.abi.fallback`): it puts the arguments in memory and has a native method call the function.
//! That one is used on every processor here. What it is given as descriptions of types are numbers of ours, or, of a struct,
//! what it wrote to memory itself.
//!
//! A few functions of the C library are here, each a method that loads and stores what the real one does. All others are the
//! script's: see `libraries.rs`.

use crate::jvm::libraries::{Called, C_LIBRARY};
use crate::jvm::link::{call, INTERFACE, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Kernel;
use crate::jvm::{Do, Element, If, Ins, Jvm, Stop, Thread, Trouble, Ty};
use crate::memory::Order;
use serde::{Deserialize, Serialize};
use Ins::*;

const FALLBACK: &str = "jdk/internal/foreign/abi/fallback/LibFallback";
const RAW: &str = "jdk/internal/loader/RawNativeLibraries";

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Foreign {
    /// The file name of a library: its handle, or 0 if there is none.
    Opens,
    /// A handle and a name: the address of that function, or 0.
    Finds,
    /// In the linker's native method, whose locals are what it is given: does the call.
    Calls,
    /// A description of a function, and a method handle: an address for C to call it.
    Stub,
    /// Its address.
    FreesStub,
    /// At the end of a method that calls Java for native code: that call returned, or threw what is on top. The native code
    /// goes on, and takes the frame away.
    CameBack { threw: bool },
}

/// What a C function's argument or result is, and what stands for it as the address of a `ffi_type`.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Scalar {
    Void,
    /// Unsigned and of one byte: a boolean.
    Truth,
    Byte,
    Char,
    Short,
    Int,
    Long,
    Float,
    Double,
    Pointer,
}

/// No address of a process's is as low as these.
const TYPES: i64 = 16;

const SCALARS: [(Scalar, &str); 13] = [
    (Scalar::Void, "void"),
    (Scalar::Truth, "uint8"),
    (Scalar::Byte, "sint8"),
    (Scalar::Char, "uint16"),
    (Scalar::Short, "sint16"),
    (Scalar::Int, "sint32"),
    (Scalar::Long, "sint64"),
    (Scalar::Float, "float"),
    (Scalar::Double, "double"),
    (Scalar::Pointer, "pointer"),
    // Java has no type for these: the linker asks for them and never uses them.
    (Scalar::Int, "uint32"),
    (Scalar::Long, "uint64"),
    (Scalar::Void, "none"),
];

impl Scalar {
    pub fn of(at: u64) -> Option<Scalar> {
        SCALARS.get((at as usize).checked_sub(TYPES as usize)?).map(|s| s.0)
    }

    fn address(self) -> i64 {
        TYPES + SCALARS.iter().position(|s| s.0 == self).expect("all are there") as i64
    }

    /// How many bytes it has. `pointer`: how many an address has.
    pub fn size(self, pointer: u8) -> u8 {
        match self {
            Scalar::Void => 0,
            Scalar::Truth | Scalar::Byte => 1,
            Scalar::Char | Scalar::Short => 2,
            Scalar::Int | Scalar::Float => 4,
            Scalar::Long | Scalar::Double => 8,
            Scalar::Pointer => pointer,
        }
    }

    pub fn descriptor(self) -> &'static str {
        match self {
            Scalar::Void => "V",
            Scalar::Truth => "Z",
            Scalar::Byte => "B",
            Scalar::Char => "C",
            Scalar::Short => "S",
            Scalar::Int => "I",
            Scalar::Long => "J",
            Scalar::Float => "F",
            Scalar::Double => "D",
            Scalar::Pointer => "Ljava/lang/foreign/MemorySegment;",
        }
    }
}

/// What `ffi_prep_cif` writes down about a function: the type of its result, where the list of those of its arguments is,
/// and how many there are.
pub mod about {
    pub const RESULT: i64 = 0;
    pub const ARGUMENTS: i64 = 8;
    pub const COUNT: i64 = 16;
    pub(super) const SIZE: i64 = 24;
}

/// The names of a C library's file, without the directory.
pub(crate) fn is_c_library(file: &str) -> bool {
    let begins = |n: &str| file.strip_prefix(n).is_some_and(|rest| rest.is_empty() || rest.starts_with('.'));
    ["libsyslookup", "libc", "libSystem", "syslookup", "msvcrt", "ucrtbase"].iter().any(|n| begins(n))
}

/// How the name of a method begins that is such a function.
pub(crate) const C_FUNCTION: &str = "the C library's ";

/// The functions of the C library that are here.
const FUNCTIONS: [&str; 26] = [
    "abs",
    "calloc",
    "free",
    "getpagesize",
    "getpid",
    "ioctl",
    "isatty",
    "labs",
    "malloc",
    "memcmp",
    "memcpy",
    "memmove",
    "memset",
    "openpty",
    "posix_madvise",
    "realloc",
    "strcat",
    "strcmp",
    "strcpy",
    "strlen",
    "strncmp",
    "tcgetattr",
    "tcsetattr",
    "tolower",
    "toupper",
    "ttyname_r",
];

/// Those that Windows has none of: a program that looks for one there finds nothing.
pub(crate) const POSIX: [&str; 8] =
    ["getpagesize", "ioctl", "isatty", "openpty", "posix_madvise", "tcgetattr", "tcsetattr", "ttyname_r"];

/// The bytes of Linux's `struct termios`: numbers of four, single ones, and the two speeds. POWER has another one.
fn modes_of_a_terminal() -> impl Iterator<Item = (i64, Element)> {
    let numbers = |all: [i64; 2]| (all[0]..all[1]).step_by(4).map(|at| (at, Element::Int));
    numbers([0, 16]).chain((16..49).map(|at| (at, Element::Byte))).chain(numbers([52, 60]))
}

pub(crate) fn is_here(function: &str) -> bool {
    FUNCTIONS.contains(&function)
}

/// Adds two numbers of an address.
const ADD: [Ins; 2] = [Do(Ty::Long, self::Do::Add), Pop(1)];

/// Such a method has these: where the result goes, where the addresses of the arguments are, and what `ffi_prep_cif` wrote,
/// for which it puts the type of the result. Behind them its own.
const RESULT: u16 = 0;
const ARGUMENTS: u16 = 1;
const TYPE: u16 = 2;
const OWN: u16 = 3;

impl Jvm {
    pub(crate) fn foreign_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let name = method.split('(').next()?;
        Some(match (class, name) {
            // Then the linker written in Java is the one that is used.
            (
                "jdk/internal/vm/ForeignLinkerSupport" | "jdk/internal/foreign/abi/ForeignLinkerSupport",
                "isSupported0",
            ) => {
                vec![Const(0), ReturnValue]
            }
            // It asks libffi whether a struct has its fields where Java says they are. There is nobody else to ask here.
            ("jdk/internal/foreign/abi/fallback/FFIType", "verifyStructType") => vec![Return],
            // Two of them have a method in Java of the same name, which is given segments and not addresses.
            (FALLBACK, "doDowncall" | "createClosure") if !method.contains("(J") => return None,
            (FALLBACK, _) => return self.linker_native(name),
            (RAW, "load0") => {
                let handle = self.put(&format!("{RAW}$RawNativeLibraryImpl"), "handle", "J");
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                let mut code = Code::new(&[Local(1), intern, Foreign(self::Foreign::Opens), SetLocal(2)]);
                code.add(&[Local(0), Local(2), Const(0), handle, Local(2), If(self::If::Eq, label(0))]);
                code.add(&[Const(1), ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            (RAW, "unload0") => vec![Return],
            // The file needn't be there, as with `System.loadLibrary`: what is in it isn't looked at.
            (RAW, "load") if method.starts_with("load(Ljava/nio/file/Path;)") => {
                let text = self.refer(call(INTERFACE, "java/nio/file/Path", "toString()Ljava/lang/String;"));
                let by_name = "load(Ljava/lang/String;)Ljdk/internal/loader/NativeLibrary;";
                vec![Local(0), Local(1), text, self.refer(call(VIRTUAL, RAW, by_name)), ReturnValue]
            }
            ("jdk/internal/loader/NativeLibrary", "findEntry0") => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                vec![Local(0), Local(2), intern, Foreign(self::Foreign::Finds), Const(0), ReturnWide]
            }
            _ => return None,
        })
    }

    fn linker_native(&mut self, name: &str) -> Option<Vec<Ins>> {
        let (int, wide) = (PutAt(Element::Int, Order::Plain), PutAt(Element::Wide, Order::Plain));
        let is_long_short = self.system.is_windows() || self.pointer() == 4;
        let aligned = self.longs_begin_at() as i64;
        // Result, arguments, and how many: as `about` has them.
        let prepares = |count: u16, result: u16, arguments: u16| {
            let mut code = Vec::new();
            for (at, from) in [(about::RESULT, result), (about::ARGUMENTS, arguments)] {
                code.extend([Const(0), Local(0), Const(0), Const(at), Const(0)]);
                code.extend(ADD);
                // GetAt and PutAt take an object, and one slot of the offset.
                code.extend([Local(from), wide]);
            }
            code.extend([Const(0), Local(0), Const(0), Const(about::COUNT), Const(0)]);
            code.extend(ADD);
            code.extend([Local(count), int, Const(0), ReturnValue]);
            code
        };
        if let Some((_, of)) = name.split_once("ffi_type_").filter(|n| n.1 != "struct") {
            let found = SCALARS.iter().position(|s| s.1 == of)?;
            return Some(vec![ConstWide(TYPES + found as i64), ReturnWide]);
        }
        Some(match name {
            "init" => vec![Const(1), ReturnValue],
            "sizeofCif" => vec![ConstWide(about::SIZE), ReturnWide],
            "ffi_default_abi" => vec![Const(2), ReturnValue],
            "ffi_type_struct" => vec![Const(STRUCT), ReturnValue],
            "ffi_sizeof_short" => vec![Const(2), ReturnValue],
            "ffi_sizeof_int" => vec![Const(4), ReturnValue],
            "ffi_sizeof_long" => vec![Const(if is_long_short { 4 } else { 8 }), ReturnValue],
            "ffi_sizeof_wchar" => vec![Const(if self.system.is_windows() { 2 } else { 4 }), ReturnValue],
            // As each processor's convention has it; those of Apple and of Windows have their own.
            "ffi_char_is_unsigned" | "ffi_wchar_is_unsigned" => {
                let is_wide = name.contains("wchar");
                let own = match &*self.architecture {
                    "aarch64" | "arm" => true,
                    "ppc64le" | "s390x" | "riscv64" => !is_wide,
                    _ => false,
                };
                let is_unsigned = if self.system.is_windows() { is_wide } else { own && !self.system.is_mac() };
                vec![Const(is_unsigned as i64), ReturnValue]
            }
            "alignof_long_long" | "alignof_double" | "alignof_int64" => vec![Const(aligned), ReturnValue],
            "ffi_prep_cif" => prepares(3, 4, 6),
            "ffi_prep_cif_var" => prepares(4, 5, 7),
            // The closure, where C calls it, and what it calls: one address for all three.
            "createClosure" => {
                let mut code = vec![Local(0), Local(2), Foreign(self::Foreign::Stub), SetLocal(4)];
                for i in 0..3 {
                    code.extend([Local(3), Const(i), Local(4), Const(0), PutElement(Element::Wide)]);
                }
                code.extend([Const(0), ReturnValue]);
                code
            }
            "freeClosure" => vec![Local(0), Foreign(self::Foreign::FreesStub), Return],
            "doDowncall" => vec![Foreign(self::Foreign::Calls), Return],
            _ => return None,
        })
    }

    /// What the address of a `long long` or a `double` in a struct is a multiple of: only the convention of 32-bit x86 has 4.
    pub fn longs_begin_at(&self) -> u64 {
        if &*self.architecture == "i386" && !self.system.is_windows() {
            4
        } else {
            8
        }
    }

    /// How many bytes an address has.
    pub fn pointer(&self) -> u8 {
        if self.width == crate::jvm::layout::Width::Bits64 {
            8
        } else {
            4
        }
    }

    /// The method that does what this function of the C library does.
    fn c_function(&mut self, function: &str) -> Result<u32, Trouble> {
        let name = format!("{C_FUNCTION}{function}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Ok(*m);
        }
        let code = self.c_code(function)?;
        Ok(self.made(&name, OWN as u32, OWN as u32 + 8, code))
    }

    fn c_code(&mut self, function: &str) -> Result<Vec<Ins>, Trouble> {
        let whole = if self.pointer() == 8 { Element::Wide } else { Element::Int };
        let each = self.pointer() as i64;
        let (byte, plain) = (GetAt(Element::Byte, Order::Plain), Order::Plain);
        let mut code = Code::new(&[Const(0), Local(TYPE), GetAt(Element::Wide, plain), SetLocal(TYPE)]);
        // Loads this argument to this local.
        let takes = |code: &mut Code, n: i64, e: Element, to: u16| {
            code.add(&[Const(0), Const(0), Local(ARGUMENTS), Const(0), Const(n * each), Const(0)]).add(&ADD);
            code.add(&[GetAt(whole, plain)]);
            code.add(&[GetAt(e, plain)]);
            code.add(&[SetLocal(to)]);
        };
        // Loads the byte at the address in a local, and at so many behind it as another says, without a sign.
        let byte_at = |of: u16, index: u16| {
            let at = [Const(0), Local(of), Const(0), Local(index), Const(0), ADD[0], ADD[1], byte];
            [&at[..], &[Const(255), Do(Ty::Int, self::Do::And)]].concat()
        };
        let byte_to = |of: u16, index: u16, value: &[Ins]| {
            let at = [Const(0), Local(of), Const(0), Local(index), Const(0), ADD[0], ADD[1]];
            [&at[..], value, &[PutAt(Element::Byte, plain)]].concat()
        };
        let copy = "jdk/internal/misc/Unsafe.copyMemory0(Ljava/lang/Object;JLjava/lang/Object;JJ)V";
        // From the address in the second local to that in the first, so many as the third says.
        let copies = |jvm: &Jvm, to: u16, from: u16, count: u16| -> Result<Vec<Ins>, Trouble> {
            let copy = *jvm.method_names.get(copy).ok_or(Stop("Unsafe without copyMemory0".into()))?;
            let [f, t, c] = [from, to, count].map(|l| [Local(l), Const(0)]);
            Ok([&[Const(0), Const(0)][..], &f, &[Const(0)], &t, &c, &[Call(copy)]].concat())
        };
        // The number in this local is the result.
        const A: u16 = OWN;
        const B: u16 = OWN + 1;
        const C: u16 = OWN + 2;
        const I: u16 = OWN + 3;
        const R: u16 = OWN + 4;
        match function {
            "malloc" => {
                takes(&mut code, 0, whole, A);
                code.add(&[Local(A), Allocate, SetLocal(R)]);
            }
            "calloc" => {
                takes(&mut code, 0, whole, A);
                takes(&mut code, 1, whole, B);
                code.add(&[Local(A), Const(0), Local(B), Const(0), Do(Ty::Long, self::Do::Mul), Pop(1), SetLocal(A)]);
                code.add(&[Local(A), Allocate, SetLocal(R), Const(0), Local(R), Local(A), Const(0), StoreBytes]);
            }
            "free" => {
                takes(&mut code, 0, whole, A);
                code.add(&[Local(A), Free, Const(0), SetLocal(R)]);
            }
            // C is how many bytes the old block has.
            "realloc" => {
                takes(&mut code, 0, whole, A);
                takes(&mut code, 1, whole, B);
                code.add(&[Local(A), SetLocal(R), Local(A), If(self::If::Eq, label(1))]);
                code.add(&[Local(A), Local(B), Resize, If(self::If::Ne, label(0)), SetLocal(C)]);
                code.add(&[Local(B), Allocate, SetLocal(R)]).add(&copies(self, R, A, C)?);
                code.add(&[Local(A), Free, Goto(label(2))]).mark(0).add(&[Pop(1), Goto(label(2))]);
                code.mark(1).add(&[Local(B), Allocate, SetLocal(R)]).mark(2);
            }
            "memcpy" | "memmove" => {
                takes(&mut code, 0, whole, A);
                takes(&mut code, 1, whole, B);
                takes(&mut code, 2, whole, C);
                code.add(&copies(self, A, B, C)?).add(&[Local(A), SetLocal(R)]);
            }
            "memset" => {
                takes(&mut code, 0, whole, A);
                takes(&mut code, 1, Element::Int, B);
                takes(&mut code, 2, whole, C);
                code.add(&[Const(0), Local(A), Local(C), Local(B), StoreBytes, Local(A), SetLocal(R)]);
            }
            "strlen" => {
                takes(&mut code, 0, whole, A);
                code.add(&[Const(0), SetLocal(R)]).mark(0).add(&byte_at(A, R));
                code.add(&[If(self::If::Eq, label(1)), Inc(R, 1), Goto(label(0))]).mark(1);
            }
            // The difference of the first two bytes that differ. `C`: after how many it stops.
            "memcmp" | "strcmp" | "strncmp" => {
                takes(&mut code, 0, whole, A);
                takes(&mut code, 1, whole, B);
                match function {
                    "strcmp" => {
                        code.add(&[Const(i32::MAX as i64), SetLocal(C)]);
                    }
                    _ => takes(&mut code, 2, whole, C),
                }
                code.add(&[Const(0), SetLocal(I), Const(0), SetLocal(R)]).mark(0);
                code.add(&[Local(I), Local(C), IfTwo(self::If::Ge, label(1))]).add(&byte_at(A, I));
                if function == "memcmp" {
                    code.add(&byte_at(B, I));
                } else {
                    code.add(&[SetLocal(R)]).add(&byte_at(B, I)).add(&[SetLocal(R + 1), Local(R), Local(R + 1)]);
                }
                code.add(&[Do(Ty::Int, self::Do::Sub), Dup(1, 0), If(self::If::Ne, label(2)), Pop(1)]);
                if function != "memcmp" {
                    code.add(&[Local(R), If(self::If::Eq, label(1))]);
                }
                code.add(&[Inc(I, 1), Goto(label(0))]).mark(2).add(&[SetLocal(R), Goto(label(3))]);
                code.mark(1).add(&[Const(0), SetLocal(R)]).mark(3);
            }
            // C is where in the first the next byte goes, I which it is of the second.
            "strcpy" | "strcat" => {
                takes(&mut code, 0, whole, A);
                takes(&mut code, 1, whole, B);
                code.add(&[Const(0), SetLocal(C), Const(0), SetLocal(I), Local(A), SetLocal(R)]);
                if function == "strcat" {
                    code.mark(0).add(&byte_at(A, C)).add(&[If(self::If::Eq, label(1)), Inc(C, 1), Goto(label(0))]);
                }
                code.mark(1).add(&byte_at(B, I)).add(&[SetLocal(R + 1)]).add(&byte_to(A, C, &[Local(R + 1)]));
                code.add(&[Inc(C, 1), Inc(I, 1), Local(R + 1), If(self::If::Ne, label(1))]);
            }
            "abs" => {
                takes(&mut code, 0, Element::Int, R);
                code.add(&[Local(R), If(self::If::Ge, label(0)), Local(R), Neg(Ty::Int), SetLocal(R)]).mark(0);
            }
            "labs" => {
                let e = if self.system.is_windows() { Element::Int } else { whole };
                takes(&mut code, 0, e, R);
                code.add(&[
                    Local(R),
                    If(self::If::Ge, label(0)),
                    Local(R),
                    Const(0),
                    Neg(Ty::Long),
                    Pop(1),
                    SetLocal(R),
                ]);
                code.mark(0);
            }
            "tolower" | "toupper" => {
                let (from, to) = if function == "tolower" { ('A', 'Z') } else { ('a', 'z') };
                takes(&mut code, 0, Element::Int, R);
                code.add(&[Local(R), Const(from as i64), IfTwo(self::If::Lt, label(0))]);
                code.add(&[Local(R), Const(to as i64), IfTwo(self::If::Gt, label(0))]);
                code.add(&[Local(R), Const(32), Do(Ty::Int, self::Do::Xor), SetLocal(R)]).mark(0);
            }
            "getpid" => {
                code.add(&[Sys(crate::jvm::native::sys::Sys::Me), SetLocal(R)]);
            }
            "getpagesize" => {
                code.add(&[Const(self.system.page(&self.architecture)), SetLocal(R)]);
            }
            // Advice changes nothing that a program sees. It is EINVAL if there is none of that number, and on Linux if the
            // address isn't a page's, except with POSIX_MADV_DONTNEED, for which glibc doesn't ask the system. Simple:
            // whether the memory is the process's isn't looked at.
            "posix_madvise" => {
                const INVALID: i64 = 22;
                const DONTNEED: i64 = 4;
                takes(&mut code, 0, whole, A);
                takes(&mut code, 2, Element::Int, C);
                code.add(&[Const(INVALID), SetLocal(R), Local(C), If(self::If::Lt, label(0))]);
                code.add(&[Local(C), Const(DONTNEED), IfTwo(self::If::Gt, label(0))]);
                if !self.system.is_mac() {
                    let within = self.system.page(&self.architecture) - 1;
                    code.add(&[Local(C), Const(DONTNEED), IfTwo(self::If::Eq, label(1))]);
                    code.add(&[Local(A), Const(0), Const(within), Const(0), Do(Ty::Long, self::Do::And), Pop(1)]);
                    code.add(&[If(self::If::Ne, label(0))]);
                }
                code.mark(1).add(&[Const(0), SetLocal(R)]).mark(0);
            }
            "isatty" => {
                takes(&mut code, 0, Element::Int, A);
                code.add(&[Local(A), Sys(Kernel::IsTerminal), SetLocal(R)]);
            }
            // Simple: errno isn't set, and a number that isn't open is no terminal (EBADF).
            "ttyname_r" => {
                const NOT_A_TERMINAL: i64 = 25;
                const TOO_LONG: i64 = 34;
                const NAME: &[u8] = b"/dev/pts/0\0";
                takes(&mut code, 0, Element::Int, A);
                takes(&mut code, 1, whole, B);
                takes(&mut code, 2, whole, C);
                code.add(&[Const(NOT_A_TERMINAL), SetLocal(R), Local(A), Sys(Kernel::IsTerminal)]);
                code.add(&[If(self::If::Eq, label(0)), Const(TOO_LONG), SetLocal(R)]);
                code.add(&[Local(C), Const(NAME.len() as i64), IfTwo(self::If::Lt, label(0))]);
                code.add(&[Const(0), SetLocal(I)]);
                for byte in NAME {
                    code.add(&byte_to(B, I, &[Const(*byte as i64)])).add(&[Inc(I, 1)]);
                }
                code.add(&[Const(0), SetLocal(R)]).mark(0);
            }
            "tcgetattr" | "tcsetattr" | "ioctl" if !self.system.is_mac() && !self.architecture.starts_with("ppc") => {
                const SIZE: i64 = 0x5413;
                const NEW_SIZE: i64 = 0x5414;
                /// Where the size is among the modes, and how many bytes it has.
                const WINDOW: std::ops::Range<i64> = 60..68;
                // Which is it there: the second argument of tcsetattr says when, the one of ioctl what.
                takes(&mut code, 0, Element::Int, A);
                takes(&mut code, if function == "tcgetattr" { 1 } else { 2 }, whole, B);
                if function != "tcgetattr" {
                    takes(&mut code, 1, Element::Int, C);
                }
                // One of them: what to load or store, and where it is behind the address in B.
                let place = |at: i64| [Const(0), Local(B), Const(0), Const(at), Const(0), ADD[0], ADD[1]];
                let loads = |code: &mut Code, at: i64, mode: i64, e: Element| {
                    code.add(&place(at)).add(&[Local(A), Const(mode), Sys(Kernel::TerminalMode), PutAt(e, plain)]);
                };
                let stores = |code: &mut Code, at: i64, mode: i64, e: Element| {
                    code.add(&[Local(A), Const(mode)]).add(&place(at)).add(&[GetAt(e, plain)]);
                    code.add(&[Sys(Kernel::SetTerminalMode), Pop(1)]);
                };
                code.add(&[Const(-1), SetLocal(R), Local(A), Sys(Kernel::IsTerminal), If(self::If::Eq, label(0))]);
                match function {
                    "tcgetattr" => modes_of_a_terminal().for_each(|(at, e)| loads(&mut code, at, at, e)),
                    // Simple: another thread can see some of them changed and others not yet.
                    "tcsetattr" => {
                        modes_of_a_terminal().for_each(|(at, e)| stores(&mut code, at, at, e));
                        const FLUSH: i64 = 2;
                        code.add(&[Local(C), Const(FLUSH), IfTwo(self::If::Ne, label(1))]);
                        code.add(&[
                            Local(A),
                            Const(crate::guest::TYPED_IS_GONE as i64),
                            Const(0),
                            Sys(Kernel::SetTerminalMode),
                            Pop(1),
                        ]);
                        code.mark(1);
                    }
                    _ => {
                        let other = self.texts.len() as u32;
                        self.texts.push("this request of the C function ioctl".into());
                        code.add(&[Local(C), Const(SIZE), IfTwo(self::If::Eq, label(1))]);
                        code.add(&[Local(C), Const(NEW_SIZE), IfTwo(self::If::Eq, label(2)), Ins::Stop(other)]).mark(1);
                        WINDOW.step_by(2).for_each(|m| loads(&mut code, m - WINDOW.start, m, Element::Short));
                        code.add(&[Goto(label(3))]).mark(2);
                        WINDOW.step_by(2).for_each(|m| stores(&mut code, m - WINDOW.start, m, Element::Short));
                        code.mark(3);
                    }
                }
                code.add(&[Const(0), SetLocal(R)]).mark(0);
            }
            _ => return Err(Stop(format!("the C function {function}")).into()),
        }
        // As long as the program says that the result is.
        for (n, s) in (10..).zip([Scalar::Int, Scalar::Long, Scalar::Pointer]) {
            let e = if s.size(self.pointer()) == 8 { Element::Wide } else { Element::Int };
            code.add(&[Local(TYPE), Const(s.address()), IfTwo(self::If::Ne, label(n))]);
            code.add(&[Const(0), Local(RESULT), Local(R)]);
            code.add(&[PutAt(e, plain), Return]).mark(n);
        }
        let none = self.texts.len() as u32;
        self.texts.push(format!("a result of this type of the C function {function}"));
        code.add(&[Local(TYPE), Const(Scalar::Void.address()), IfTwo(self::If::Eq, label(20)), Ins::Stop(none)]);
        Ok(code.mark(20).add(&[Return]).end())
    }
}

/// What the linker writes as the type of a struct.
pub const STRUCT: i64 = 13;

/// What is called, in the linker's native method, whose locals begin there.
pub fn function(thread: &Thread, base: u32) -> u64 {
    thread.slots[base as usize + 2] as u64
}

fn base(thread: &Thread) -> u32 {
    thread.frames.last().map_or(0, |f| f.base)
}

impl Foreign {
    /// Whether it is the script's to do.
    pub(crate) fn is_played(self, jvm: &Jvm, thread: &Thread) -> bool {
        match self {
            Foreign::Finds => {
                let handle = thread.top(1);
                handle != 0 && (handle != C_LIBRARY || jvm.adds_to_c().is_some())
            }
            Foreign::Calls => match jvm.code_at(function(thread, base(thread))) {
                Some(Called::Function { library, .. }) => *library != C_LIBRARY,
                _ => false,
            },
            Foreign::CameBack { .. } => true,
            _ => false,
        }
    }

    pub(crate) fn done(self, jvm: &mut Jvm, thread: &mut Thread) -> Result<(), Trouble> {
        match self {
            Foreign::Opens => {
                let name = jvm.literal(thread.pop())?.to_string();
                let handle = jvm.opens_library(&name);
                thread.slots.push(handle);
            }
            Foreign::Finds => {
                let name = jvm.literal(thread.top(0))?.to_string();
                let at = if thread.top(1) == C_LIBRARY { jvm.finds_in_c(&name)? } else { 0 };
                thread.drop(2);
                thread.slots.push(at);
            }
            Foreign::Calls => {
                let at = function(thread, base(thread));
                let name = match jvm.code_at(at) {
                    Some(Called::Function { name, .. }) => name.clone(),
                    Some(Called::Java { .. }) => return Err(Stop("a call of an upcall stub from Java".into()).into()),
                    Some(Called::Freed) => {
                        return Err(Stop("a call of an upcall stub whose arena is closed".into()).into())
                    }
                    None => return Err(Stop(format!("a call of address {at}, where no function is")).into()),
                };
                let m = jvm.c_function(&name)?;
                let base = thread.frames.last().expect("it is in one").base as usize;
                [4, 6, 0].map(|l| thread.slots[base + l]).into_iter().for_each(|v| thread.slots.push(v));
                thread.call(jvm, m)?;
            }
            Foreign::Stub => {
                let (target, about) = (thread.pop(), thread.pop());
                let at = jvm.new_called(Called::Java { about: about as u64, target })?;
                thread.slots.push(at);
            }
            Foreign::FreesStub => {
                let at = thread.pop();
                jvm.frees_stub(at as u64);
            }
            Foreign::CameBack { .. } => return Err(Stop("native code that has called Java".into()).into()),
        }
        Ok(())
    }
}
