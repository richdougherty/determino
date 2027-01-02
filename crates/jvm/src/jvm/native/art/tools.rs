//! What Android's library asks of the runtime about itself, for its tools: compiled files of a program's classes (there
//! are none), how classes may be compiled, traces for a profiler, the debugger's own server.

use crate::jvm::android::dex_files::DexFiles;
use crate::jvm::link::{call, SPECIAL, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Call_;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use serde::{Deserialize, Serialize};
use Ins::*;

const TEXT: &str = "Ljava/lang/String;";
const ILLEGAL: &str = "java/lang/IllegalArgumentException";

/// The names of the ways in which `dex2oat` can compile, each with the one that it is today.
const FILTERS: [(&str, &str); 16] = [
    ("assume-verified", "assume-verified"),
    ("verify-none", "assume-verified"),
    ("extract", "verify"),
    ("verify", "verify"),
    ("verify-at-runtime", "verify"),
    ("verify-profile", "verify"),
    ("interpret-only", "verify"),
    ("quicken", "verify"),
    ("space-profile", "space-profile"),
    ("space", "space"),
    ("balanced", "speed"),
    ("time", "space"),
    ("speed-profile", "speed-profile"),
    ("speed", "speed"),
    ("everything-profile", "everything-profile"),
    ("everything", "everything"),
];

/// What is asked about such a name.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Filter {
    Is,
    ByProfile,
    Verifies,
    Compiles,
    /// The name of the same one without a profile, or none if it is itself that.
    WithoutProfile,
    /// The same of the one for a program that is run safely.
    Safe,
}

impl Filter {
    /// 1 and 0 for yes and no, or a name.
    pub(crate) fn of(self, name: &str) -> Result<bool, Option<&'static str>> {
        let is = FILTERS.iter().find(|f| f.0 == name).map(|f| f.1);
        let by_profile = is.is_some_and(|f| f.ends_with("-profile"));
        let compiles = is.is_some_and(|f| !matches!(f, "verify" | "assume-verified"));
        match self {
            Filter::Is => Ok(is.is_some()),
            Filter::ByProfile => Ok(by_profile),
            Filter::Verifies => Ok(is.is_some_and(|f| f != "assume-verified")),
            Filter::Compiles => Ok(compiles),
            Filter::WithoutProfile => Err(is.and_then(|f| f.strip_suffix("-profile"))),
            Filter::Safe => Err(compiles.then_some("verify")),
        }
    }
}

/// Whether ART can read this text for the loaders of a program: `PCL[a.jar*123:b.jar*4]{PCL[lib.jar*5]#…};DLC[]`, each
/// loader followed by its parent.
pub(crate) fn is_context(text: &str) -> bool {
    text.is_empty() || text == "=UnsupportedClassLoaderContext=" || loaders(text)
}

fn loaders(mut left: &str) -> bool {
    while !left.is_empty() {
        let open = left.find('{');
        let one = match left.find(';') {
            None => std::mem::take(&mut left),
            Some(end) if open.is_none_or(|o| o > end) => {
                let one = &left[..end];
                left = &left[end + 1..];
                one
            }
            Some(_) => {
                let Some(close) = closing(left, open.expect("one before")) else { return false };
                let (one, rest) = left.split_at(close + 1);
                left = match rest.strip_prefix(';') {
                    Some("") => return false,
                    Some(rest) => rest,
                    None if rest.is_empty() => rest,
                    None => return false,
                };
                one
            }
        };
        if !loader(one) {
            return false;
        }
    }
    true
}

fn closing(text: &str, open: usize) -> Option<usize> {
    let mut depth = 0;
    text.char_indices().skip_while(|c| c.0 < open).find_map(|(i, c)| {
        depth += (c == '{') as i32 - (c == '}') as i32;
        (depth == 0).then_some(i)
    })
}

fn loader(text: &str) -> bool {
    let Some(of) = ["PCL", "DLC", "IMC"].iter().find_map(|k| text.strip_prefix(k)) else { return false };
    let Some((files, rest)) = of.strip_prefix('[').and_then(|o| o.split_once(']')) else { return false };
    if files.split(':').any(|f| f.split('*').count() > 2) {
        return false;
    }
    if rest.is_empty() {
        return true;
    }
    let Some(libraries) = rest.strip_prefix('{').and_then(|r| r.strip_suffix('}')) else { return false };
    let mut depth = 0;
    let libraries = libraries.split(|c| {
        depth += (c == '{') as i32 - (c == '}') as i32;
        c == '#' && depth == 0
    });
    let all: Vec<_> = libraries.collect();
    all == [""] || all.into_iter().all(|l| loaders(l.strip_prefix('~').unwrap_or(l)))
}

impl Jvm {
    /// Throws this class with a text between two others.
    pub(super) fn throws_around(&mut self, class: &str, before: &str, after: &str) -> Ins {
        let name = format!("throw {class}: {before}…{after}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
        let init = self.refer(call(SPECIAL, class, &format!("<init>({TEXT})V")));
        let [before, after] = [before, after].map(|t| self.refer(Ref::Text(t.into())));
        let new = self.refer(Ref::New(class.into()));
        Call(self.made(&name, 1, 1, vec![new, Dup(1, 0), before, Local(0), concat, after, concat, init, Throw]))
    }

    /// Goes to this label if the text in a local is one of these.
    fn if_one_of(&mut self, code: &mut Code, text: u16, of: &[&str], to: u32) {
        let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
        for t in of {
            code.add(&[Local(text), self.refer(Ref::Text(t.to_string())), equals, If(self::If::Ne, label(to))]);
        }
    }

    /// A processor's name in a local must be one that ART knows.
    fn processor(&mut self, code: &mut Code, local: u16) {
        self.if_one_of(code, local, &["x86_64", "x86", "arm64", "arm", "riscv64"], 90);
        let wrong = self.throws_around(ILLEGAL, "Instruction set ", " is invalid.");
        code.add(&[Local(local), wrong]).mark(90);
    }

    /// Adds: whether there is such a file, 1 or 0.
    pub(super) fn there(&mut self, local: u16) -> [Ins; 3] {
        let bytes = self.bytes_of_text();
        let name = "whether Android's runtime finds a file";
        let there = self.method_names.get(name).copied().unwrap_or_else(|| {
            let mut code = Code::new(&[Local(0), Sys(Call_::Stat { path: true }), If(self::If::Lt, label(0))]);
            let code = code.add(&[Const(1), ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end();
            self.made(name, 1, 1, code)
        });
        [Local(local), bytes, Call(there)]
    }

    pub(super) fn art_tools(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (name, _) = method.split_once('(')?;
        let mut code = Code::new(&[]);
        const FILE: &str = "dalvik/system/DexFile";
        // The constant of that text, for the runtime to read.
        let constant = self.refer(call(VIRTUAL, "java/lang/String", &format!("intern(){TEXT}")));
        let filter = |f: Filter| vec![Local(0), constant, Dexes(DexFiles::Filter(f)), ReturnValue];
        let not_enabled = "virtual threads on Android 17: its runtime has them switched off, and ends the process";
        Some(match (class, name) {
            (FILE, "isValidCompilerFilter") => filter(Filter::Is),
            (FILE, "isProfileGuidedCompilerFilter") => filter(Filter::ByProfile),
            (FILE, "isVerifiedCompilerFilter") => filter(Filter::Verifies),
            (FILE, "isOptimizedCompilerFilter") => filter(Filter::Compiles),
            (FILE, "getNonProfileGuidedCompilerFilter" | "getSafeModeCompilerFilter") => {
                let of = if name.starts_with("getSafe") { Filter::Safe } else { Filter::WithoutProfile };
                code.add(&[Local(0), constant, Dexes(DexFiles::Filter(of)), SetLocal(1)]);
                code.add(&[Local(1), If(self::If::Eq, label(0)), Local(1), ReturnValue]).mark(0);
                code.add(&[Local(0), ReturnValue]).end()
            }
            (FILE, "isReadOnlyJavaDclEnforced") => vec![Const(0), ReturnValue],
            // A file, and then the processor, the filter and so on. There are no compiled files beside any.
            (FILE, "isDexOptNeeded") => {
                code.add(&self.there(0)).add(&[If(self::If::Eq, label(0)), Const(1), ReturnValue]).mark(0);
                code.add(&[Local(0), self.throws_around("java/io/FileNotFoundException", "", "")]).end()
            }
            (FILE, "getDexOptNeeded") => {
                code.add(&self.there(0)).add(&[If(self::If::Ne, label(0))]);
                code.add(&[Local(0), self.throws_around("java/io/FileNotFoundException", "", "")]).mark(0);
                self.processor(&mut code, 1);
                let wrong = self.throws_around(ILLEGAL, "Compiler filter ", " is invalid.");
                code.add(&[
                    Local(2),
                    constant,
                    Dexes(DexFiles::Filter(Filter::Is)),
                    If(self::If::Ne, label(1)),
                    Local(2),
                    wrong,
                ]);
                // From scratch.
                code.mark(1).add(&[Const(1), ReturnValue]).end()
            }
            (FILE, "getDexFileOptimizationStatus") => {
                self.processor(&mut code, 1);
                let array = self.refer(Ref::NewArray(format!("[{TEXT}")));
                let [unknown, apk] = ["unknown", "run-from-apk"].map(|t| self.refer(Ref::Text(t.into())));
                code.add(&[Const(2), array, SetLocal(2)]);
                code.add(&self.there(0))
                    .add(&[If(self::If::Eq, label(0)), apk, Goto(label(1))])
                    .mark(0)
                    .add(&[unknown]);
                code.mark(1).add(&[SetLocal(3)]);
                let put = PutElement(Element::Reference);
                code.add(&[Local(2), Const(0), Local(3), put, Local(2), Const(1), unknown, put]);
                code.add(&[Local(2), ReturnValue]).end()
            }
            (FILE, "getDexFileOutputPaths") => {
                self.processor(&mut code, 1);
                code.add(&[Const(0), ReturnValue]).end()
            }
            (FILE, "getStaticSizeOfDexFile") => {
                // Its cookie: an array of longs, the first for the compiled file.
                let array = self.refer(Ref::Cast("[J".into()));
                code.add(&[ConstWide(0), SetLocalWide(2), Const(1), SetLocal(4)]).mark(0);
                code.add(&[Local(4), Local(0), array, Length, IfTwo(self::If::Ge, label(1)), LocalWide(2)]);
                code.add(&[
                    Local(0),
                    Local(4),
                    GetElement(Element::Wide),
                    Pop(1),
                    Const(1),
                    Do(Ty::Int, self::Do::Sub),
                    Dexes(DexFiles::Size),
                ]);
                code.add(&[Const(0), Do(Ty::Long, self::Do::Add), SetLocalWide(2), Inc(4, 1), Goto(label(0))]);
                code.mark(1).add(&[LocalWide(2), ReturnWide]).end()
            }
            ("dalvik/system/VMRuntime", "isValidClassLoaderContext") => {
                let none = Some("encoded_class_loader_context == null".into());
                let none = Call(self.thrower("java/lang/NullPointerException", none));
                code.add(&[Local(0), If(self::If::Ne, label(0)), none]).mark(0);
                code.add(&[Local(0), constant, Dexes(DexFiles::IsContext), ReturnValue]).end()
            }
            ("dalvik/system/VMRuntime", "getBaseApkOptimizationInfo") => {
                const INFO: &str = "dalvik/system/DexFile$OptimizationInfo";
                let unknown = self.refer(Ref::Text("unknown".into()));
                let init = self.refer(call(SPECIAL, INFO, &format!("<init>({TEXT}{TEXT})V")));
                vec![self.refer(Ref::New(INFO.into())), Dup(1, 0), unknown, unknown, init, ReturnValue]
            }
            ("dalvik/system/VMRuntime", "isBootClassPathOnDisk") => {
                // The library's images are there for these two.
                self.processor(&mut code, 0);
                self.if_one_of(&mut code, 0, &["x86_64", "x86"], 0);
                code.add(&[Const(0), ReturnValue]).mark(0).add(&[Const(1), ReturnValue]).end()
            }
            ("dalvik/system/ZygoteHooks", "nativeZygoteLongSuspendOk") => vec![Const(1), ReturnValue],
            ("dalvik/system/ZygoteHooks", "startZygoteNoThreadCreation" | "stopZygoteNoThreadCreation") => vec![Return],
            // Nothing takes a trace, and no debugger has come by this way.
            ("com/android/i18n/util/ATrace", _) => vec![Return],
            ("libcore/util/LibcoreStatsLog", _) => vec![Return],
            ("org/apache/harmony/dalvik/ddmc/DdmServer", "isDdmDisabled") => vec![Const(0), ReturnValue],
            ("org/apache/harmony/dalvik/ddmc/DdmServer", "nativeSendChunk") => vec![Return],
            (
                "org/apache/harmony/dalvik/ddmc/DdmVmInternal",
                "setThreadNotifyEnabled" | "setRecentAllocationsTrackingEnabled",
            ) => vec![Return],
            ("java/lang/Throwable", "nativeFillInStackTrace") => {
                code.add(&[self.refer(Ref::New("java/lang/Object".into())), SetLocal(0), Local(0), Trace, Pop(1)]);
                code.add(&[Local(0), ReturnValue]).end()
            }
            (
                "java/lang/Thread",
                "acquireThinLockId" | "releaseThinLockId" | "parkVirtualInternal" | "setCurrentThreadNative",
            )
            | ("jdk/internal/vm/Continuation", "doYieldNative") => vec![self.unmodelled(not_enabled)],
            _ => return self.art_debug(class, method),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::{is_context, Filter};

    #[test]
    fn the_loaders_of_a_program_are_read_as_art_reads_them() {
        for right in ["", "PCL[]", "PCL[a.jar*123]", "DLC[a*1:b*2];PCL[]", "PCL[]{PCL[x*1]#PCL[y*2]{PCL[]}};IMC[]"] {
            assert!(is_context(right), "{right}");
        }
        for wrong in ["no", "PCL[", "&", "PCL[];x", "PCL[]{PCL[]", "PCL[]{PCL[]};"] {
            assert!(!is_context(wrong), "{wrong}");
        }
    }

    #[test]
    fn a_way_to_compile_has_one_without_a_profile_and_one_for_safety() {
        assert_eq!(Filter::WithoutProfile.of("speed-profile"), Err(Some("speed")));
        assert_eq!(Filter::WithoutProfile.of("verify-profile"), Err(None));
        assert_eq!(Filter::Safe.of("time"), Err(Some("verify")));
        assert_eq!(Filter::Safe.of("extract"), Err(None));
        assert_eq!(Filter::Verifies.of("verify-none"), Ok(false));
        assert_eq!(Filter::Is.of("run-from-apk"), Ok(false));
    }
}
