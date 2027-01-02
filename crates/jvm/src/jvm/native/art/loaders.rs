//! How Android's class loaders and its runtime find classes: in the library, in the DEX files of the class path, and in those
//! that a program opens.

use crate::jvm::android::dex_files::DexFiles;
use crate::jvm::instructions::About;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Asks;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use Ins::{Dexes, Sys, *};

const LOADER: &str = "java/lang/ClassLoader";
const ABSENT: &str = "java/lang/ClassNotFoundException";
const TEXT: &str = "Ljava/lang/String;";
const IO_EXCEPTION: &str = "java/io/IOException";

/// Of the library, in the order of its jars.
pub(super) const JARS: [&str; 7] = [
    "/apex/com.android.art/javalib/core-oj.jar",
    "/apex/com.android.art/javalib/core-libart.jar",
    "/apex/com.android.art/javalib/okhttp.jar",
    "/apex/com.android.art/javalib/bouncycastle.jar",
    "/apex/com.android.art/javalib/apache-xml.jar",
    "/apex/com.android.i18n/javalib/core-icu4j.jar",
    "/apex/com.android.conscrypt/javalib/conscrypt.jar",
];

impl Jvm {
    /// Makes the loader of the program's class path, which is then that of the main thread, in local 0. Uses local 3.
    pub(super) fn makes_programs_loader(&mut self) -> Vec<Ins> {
        let of = self.refer(call(STATICALLY, LOADER, "getSystemClassLoader()Ljava/lang/ClassLoader;"));
        let context = self.put("java/lang/Thread", "contextClassLoader", "Ljava/lang/ClassLoader;");
        vec![of, SetLocal(3), Local(3), Dexes(DexFiles::IsPrograms), Local(0), Local(3), context, Const(0), SetLocal(3)]
    }

    /// The loader of the class in this local, or null where Android's library says null of its own.
    fn loader_or_null(&mut self, class: u16) -> Vec<Ins> {
        let mut code = Code::new(&[Local(class), AboutClass(About::Loader), If(self::If::Eq, label(0))]);
        code.add(&[Local(class), AboutClass(About::Loader), ReturnValue]).mark(0);
        code.add(&[Local(class), AboutClass(About::Program), If(self::If::Eq, label(1))]);
        code.add(&[Dexes(DexFiles::Programs), ReturnValue]).mark(1).add(&[Const(0), ReturnValue]).end()
    }

    pub(super) fn art_loaders(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (name, _) = method.split_once('(')?;
        let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
        Some(match (class, name) {
            ("java/lang/Class", "classForName") => self.art_for_name(),
            ("java/lang/Class", "getClassLoader") => {
                let boot = self.refer(call(
                    STATICALLY,
                    "java/lang/BootClassLoader",
                    "getInstance()Ljava/lang/BootClassLoader;",
                ));
                let of = self.loader_or_null(0);
                let of = self.made("the loader of a class on Android", 1, 1, of);
                let mut code = Code::new(&[Local(0), IsPrimitive, If(self::If::Eq, label(0)), Const(0), ReturnValue]);
                code.mark(0).add(&[Local(0), Call(of), SetLocal(1), Local(1), If(self::If::Eq, label(1))]);
                code.add(&[Local(1), ReturnValue]).mark(1).add(&[boot, ReturnValue]).end()
            }
            // Of a loader that the runtime knows its way in, it finds the class now.
            ("java/lang/VMClassLoader", "findLoadedClass") => {
                let mut code = Code::new(&[Local(0), LoaderNumber, If(self::If::Eq, label(0))]);
                code.add(&[Local(1), intern, Local(0), LoadedBy(false), ReturnValue]).mark(0);
                code.add(&[Local(1), intern, ClassForName, SetLocal(2), Local(2), If(self::If::Eq, label(1))]);
                code.add(&[Local(0), Dexes(DexFiles::Programs), IfTwo(self::If::Eq, label(1))]);
                code.add(&[Local(2), AboutClass(About::Program), If(self::If::Eq, label(1)), Const(0), SetLocal(2)]);
                code.mark(1).add(&[Local(2), ReturnValue]).end()
            }
            ("java/lang/VMClassLoader", "getBootClassPathEntries") => {
                let all: Vec<_> = (0..).zip(JARS).collect();
                self.texts(all.len() as i64, &all)
            }
            ("dalvik/system/VMStack", "getCallingClassLoader") => {
                let mut code = vec![Const(2), CallerAt, SetLocal(0)];
                let at = code.len() as u32;
                let of = self.loader_or_null(0);
                code.extend(of.into_iter().map(|i| if let If(how, to) = i { If(how, to + at) } else { i }));
                code
            }
            ("dalvik/system/VMStack", "getClosestUserClassLoader") => {
                let of = self.loader_or_null(0);
                let of = self.made("the loader of a class on Android", 1, 1, of);
                let mut code = Code::new(&[Const(1), SetLocal(0)]);
                code.mark(0).add(&[Local(0), CallerAt, SetLocal(1), Local(1), If(self::If::Eq, label(1))]);
                code.add(&[Local(1), Call(of), SetLocal(2), Inc(0, 1), Local(2), If(self::If::Eq, label(0))]);
                code.add(&[Local(2), ReturnValue]).mark(1).add(&[Const(0), ReturnValue]).end()
            }
            ("dalvik/system/DexFile", _) => return self.art_dex_file(name),
            _ => return None,
        })
    }

    /// Name, whether it is to be initialized, loader.
    fn art_for_name(&mut self) -> Vec<Ins> {
        let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
        let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
        let new = self.refer(Ref::New(ABSENT.into()));
        let init = self.refer(call(SPECIAL, ABSENT, &format!("<init>({TEXT})V")));
        let caused = self.refer(call(SPECIAL, ABSENT, &format!("<init>({TEXT}Ljava/lang/Throwable;)V")));
        // The part that may fail is a method of its own: whatever comes of it is a cause.
        let finds = {
            let mut code = Code::new(&[Local(1), LoaderNumber, If(self::If::Eq, label(0))]);
            code.add(&[Local(0), Local(1), LoadedBy(true), ReturnValue]).mark(0);
            code.add(&[Local(0), ClassForName, SetLocal(2), Local(2), If(self::If::Eq, label(1))]);
            code.add(&[Local(1), Dexes(DexFiles::Programs), IfTwo(self::If::Eq, label(2))]);
            code.add(&[Local(2), AboutClass(About::Program), If(self::If::Ne, label(1))]).mark(2);
            code.add(&[Local(2), ReturnValue]).mark(1);
            code.add(&[Local(1), If(self::If::Eq, label(3))]);
            code.add(&[new, Dup(1, 0), Local(0), Dexes(DexFiles::Holds), init, Throw]).mark(3);
            // One that there is from the start, without a trace.
            code.add(&[Call(self.not_of_boot()), Const(0), ReturnValue]).end()
        };
        let finds = self.made("the class of a name on Android", 2, 3, finds);
        let mut code = vec![Local(0), Local(1), Call(finds), ReturnValue];
        code.extend([SetLocal(1), new, Dup(1, 0), Local(0), Local(1), caused, Throw]);
        let tries = self.made("the class of a name on Android, or why there is none", 2, 2, code);
        if self.methods[tries as usize].handlers.is_empty() {
            self.methods[tries as usize].handlers.push(crate::jvm::Handler { from: 0, to: 3, at: 4, class: None });
        }
        let mut code = Code::new(&[Local(0), intern, SetLocal(0), Local(0), Dexes(DexFiles::IsName)]);
        code.add(&[If(self::If::Ne, label(0)), new, Dup(1, 0), self.refer(Ref::Text("Invalid name: ".into()))]);
        code.add(&[Local(0), concat, init, Throw]).mark(0);
        code.add(&[Local(0), Local(2), Call(tries), SetLocal(3), Local(1), If(self::If::Eq, label(1))]);
        code.add(&[Local(3), InitClass]).mark(1).add(&[Local(3), ReturnValue]).end()
    }

    /// Reads the file by the path in local 0 as a whole: an array, or 0. Android maps it.
    fn reads_whole_file(&mut self) -> Ins {
        let name = "the reading of a DEX file";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
        let array = self.refer(Ref::NewArray("[B".into()));
        let mut code = Code::new(&[Local(0), bytes, Const(0), Const(0), Sys(Asks::Open), SetLocal(1)]);
        code.add(&[Local(1), If(self::If::Ge, label(0)), Const(0), ReturnValue]).mark(0);
        code.add(&[Local(1), Sys(Asks::Stat { path: false }), Pop(1), Pop(1), Pop(1), Pop(1), SetLocal(2), Pop(1)]);
        code.add(&[Local(2), array, SetLocal(3), Const(0), SetLocal(4)]);
        code.mark(1).add(&[Local(4), Local(2), IfTwo(self::If::Ge, label(2)), Local(1), Local(3), Local(4)]);
        code.add(&[Local(2), Local(4), Do(Ty::Int, self::Do::Sub), Sys(Asks::Read { at: false }), SetLocal(5)]);
        code.add(&[Local(5), If(self::If::Le, label(2)), Local(4), Local(5), Do(Ty::Int, self::Do::Add)]);
        code.add(&[SetLocal(4), Goto(label(1))]).mark(2).add(&[Local(1), Sys(Asks::Close), Pop(1)]);
        let code = code.add(&[Local(3), ReturnValue]).end();
        Call(self.made(name, 1, 6, code))
    }

    fn art_dex_file(&mut self, name: &str) -> Option<Vec<Ins>> {
        let (longs, element) = (self.refer(Ref::NewArray("[J".into())), self::Element::Wide);
        // What Java has of them: a place for an OAT file, and then each DEX file's number and one more.
        let cookie = |code: &mut Code, first: u16, count: u16, to: u16| {
            code.add(&[
                Local(count),
                Const(1),
                Do(Ty::Int, self::Do::Add),
                longs,
                SetLocal(to),
                Const(0),
                SetLocal(12),
            ]);
            code.mark(20).add(&[Local(12), Local(count), IfTwo(self::If::Ge, label(21)), Local(to), Local(12)]);
            code.add(&[Const(1), Do(Ty::Int, self::Do::Add), Local(first), Local(12), Do(Ty::Int, self::Do::Add)]);
            code.add(&[Const(1), Do(Ty::Int, self::Do::Add), Convert(Ty::Int, Ty::Long), PutElement(element)]);
            code.add(&[Inc(12, 1), Goto(label(20))]).mark(21);
        };
        // The number of the file at this index of the cookie in this local.
        let file = |cookie: u16, at: u16| {
            let number = [Local(cookie), Local(at), GetElement(element), Convert(Ty::Long, Ty::Int)];
            [&number[..], &[Const(1), Do(Ty::Int, self::Do::Sub)]].concat()
        };
        let mut code = Code::new(&[]);
        Some(match name {
            "openDexFileNative" => {
                let read = self.reads_whole_file();
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                let failed = self.refer(Ref::Text("Failed to open dex files from ".into()));
                let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
                let init = self.refer(call(SPECIAL, IO_EXCEPTION, &format!("<init>({TEXT})V")));
                code.add(&[Local(0), read, SetLocal(8), Const(-3), SetLocal(6), Local(8), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), intern, Local(8), Local(3), Dexes(DexFiles::Open), SetLocal(7), SetLocal(6)]);
                code.add(&[Local(6), If(self::If::Lt, label(0))]);
                cookie(&mut code, 6, 7, 9);
                code.add(&[Local(9), ReturnValue]).mark(0);
                // Simple: why, in fewer words where the file is damaged.
                code.add(&[self.refer(Ref::New(IO_EXCEPTION.into())), Dup(1, 0), failed, Local(0), concat]);
                let why = [
                    (-3, " because: Unable to open '"),
                    (-2, " because: Entry not found"),
                    (-1, " because: Expected valid zip or dex file: '"),
                ];
                for (i, (n, why)) in (1..).zip(why) {
                    code.add(&[Local(6), Const(n), IfTwo(self::If::Ne, label(i))]);
                    code.add(&[self.refer(Ref::Text(why.into())), concat]);
                    if n != -2 {
                        let ends = if n == -3 { "' : No such file or directory" } else { "'" };
                        code.add(&[Local(0), concat, self.refer(Ref::Text(ends.into())), concat]);
                    }
                    code.mark(i);
                }
                code.add(&[init, Throw]).end()
            }
            // Buffers, their arrays, where the part of each begins and ends, loader, elements.
            "openInMemoryDexFilesNative" => {
                let part = self.refer(call(STATICALLY, "java/util/Arrays", "copyOfRange([BII)[B"));
                let direct = self.unmodelled("DEX files in a direct buffer on Android");
                let init = self.refer(call(SPECIAL, IO_EXCEPTION, &format!("<init>({TEXT})V")));
                code.add(&[Const(-1), SetLocal(6), Const(0), SetLocal(7), Const(0), SetLocal(8)]).mark(0);
                code.add(&[Local(8), Local(1), Length, IfTwo(self::If::Ge, label(3))]);
                code.add(&[Local(1), Local(8), GetElement(Element::Reference), SetLocal(9), Local(9)]);
                code.add(&[If(self::If::Ne, label(1)), direct]).mark(1).add(&[Local(9)]);
                for all in [2, 3] {
                    code.add(&[Local(all), Local(8), GetElement(Element::Int)]);
                }
                code.add(&[
                    part,
                    SetLocal(9),
                    Const(0),
                    Local(9),
                    Local(4),
                    Dexes(DexFiles::Open),
                    SetLocal(10),
                    SetLocal(9),
                ]);
                code.add(&[Local(10), If(self::If::Ne, label(2)), self.refer(Ref::New(IO_EXCEPTION.into()))]);
                code.add(&[
                    Dup(1, 0),
                    self.refer(Ref::Text("Failed to open dex files from memory: Invalid file".into())),
                ]);
                code.add(&[init, Throw]).mark(2).add(&[Local(8), If(self::If::Ne, label(4)), Local(9), SetLocal(6)]);
                code.mark(4).add(&[Inc(7, 1), Inc(8, 1), Goto(label(0))]).mark(3);
                cookie(&mut code, 6, 7, 9);
                code.add(&[Local(9), ReturnValue]).end()
            }
            // Name, loader, cookie, the DexFile.
            "defineClassNative" => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                code.add(&[Local(0), intern, SetLocal(0), Const(1), SetLocal(4)]).mark(0);
                code.add(&[Local(4), Local(2), Length, IfTwo(self::If::Lt, label(1)), Const(0), ReturnValue]).mark(1);
                code.add(&[Local(0)]).add(&file(2, 4)).add(&[Dup(1, 0), SetLocal(5), Dexes(DexFiles::Find)]);
                code.add(&[SetLocal(6), Inc(4, 1), Local(6), If(self::If::Lt, label(0))]);
                code.add(&[Local(1), LoaderNumber, If(self::If::Ne, label(2)), Local(0), ClassForName, SetLocal(7)]);
                // The program's own loader can be given a file that isn't on the class path, too.
                code.add(&[Local(7), If(self::If::Ne, label(4)), Local(1), If(self::If::Ne, label(2))]).mark(4);
                code.add(&[Local(7), ReturnValue]);
                code.mark(2).add(&[Local(0), Local(1), LoadedBy(false), SetLocal(7), Local(7)]);
                code.add(&[If(self::If::Eq, label(3)), Local(7), ReturnValue]).mark(3);
                code.add(&[Const(0), SetLocal(7)]);
                let at = code.len();
                let mut code = code.end();
                let define = self.defines([1, 0, 7, 5, 6, 7]);
                code.extend(define.into_iter().map(|i| match i {
                    If(how, to) => If(how, to + at),
                    IfTwo(how, to) => IfTwo(how, to + at),
                    Goto(to) => Goto(to + at),
                    i => i,
                }));
                code
            }
            "getClassNameList" => {
                let array = self.refer(Ref::NewArray("[Ljava/lang/String;".into()));
                code.add(&[Const(0), SetLocal(1), Const(1), SetLocal(2)]).mark(0);
                code.add(&[Local(2), Local(0), Length, IfTwo(self::If::Ge, label(1)), Local(1)]).add(&file(0, 2));
                code.add(&[Dexes(DexFiles::Count), Do(Ty::Int, self::Do::Add), SetLocal(1), Inc(2, 1)]);
                code.add(&[Goto(label(0))]).mark(1).add(&[Local(1), array, SetLocal(3), Const(0), SetLocal(1)]);
                code.add(&[Const(1), SetLocal(2)]).mark(2);
                code.add(&[Local(2), Local(0), Length, IfTwo(self::If::Ge, label(5)), Const(0), SetLocal(4)]).mark(3);
                code.add(&[Local(4)]).add(&file(0, 2)).add(&[Dexes(DexFiles::Count), IfTwo(self::If::Ge, label(4))]);
                code.add(&[Local(3), Local(1)]).add(&file(0, 2)).add(&[Local(4), Dexes(DexFiles::NameAt)]);
                code.add(&[PutElement(Element::Reference), Inc(1, 1), Inc(4, 1), Goto(label(3))]).mark(4);
                code.add(&[Inc(2, 1), Goto(label(2))]).mark(5).add(&[Local(3), ReturnValue]).end()
            }
            // The classes that came of it stay.
            "closeDexFile" => vec![Const(1), ReturnValue],
            "isBackedByOatFile" => vec![Const(0), ReturnValue],
            "setTrusted" => {
                let says = "Can't exempt class, process is not debuggable.";
                vec![Call(self.thrower("java/lang/SecurityException", Some(says.into())))]
            }
            "verifyInBackgroundNative" => vec![Return],
            _ => return None,
        })
    }
}
