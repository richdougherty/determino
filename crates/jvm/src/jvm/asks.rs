//! What the `java` command does besides running a program: it tells of its version, its options or its modules, tries whether
//! the main class is there, or compiles a source file first. The JDK's own code does all that, and has the words for it.

use crate::jvm::link::{call, STATICALLY};
use crate::jvm::{Ins, Jvm, Ref};
use serde::{Deserialize, Serialize};
use Ins::*;

const HELPER: &str = "sun/launcher/LauncherHelper";

/// Those with one hyphen are answered on the standard error, those with two on the standard output.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Asks {
    Version {
        ends: bool,
    },
    Modules,
    Help {
        of_x: bool,
    },
    /// The main class is loaded, and that's it.
    DryRun,
}

/// The options with what each asks.
const ALL: [(&str, Asks); 12] = [
    ("-version", Asks::Version { ends: true }),
    ("--version", Asks::Version { ends: true }),
    ("-showversion", Asks::Version { ends: false }),
    ("--show-version", Asks::Version { ends: false }),
    ("--list-modules", Asks::Modules),
    ("-help", Asks::Help { of_x: false }),
    ("--help", Asks::Help { of_x: false }),
    ("-h", Asks::Help { of_x: false }),
    ("-?", Asks::Help { of_x: false }),
    ("-X", Asks::Help { of_x: true }),
    ("--help-extra", Asks::Help { of_x: true }),
    ("--dry-run", Asks::DryRun),
];

/// Followed by a module's name.
const DESCRIBES: &str = "--describe-module=";
/// The main class is the one that compiles the program's first argument, a source file, and runs it.
const SOURCE: &str = "--source-launcher";

pub(crate) fn asks(text: &str) -> bool {
    text == SOURCE || text.starts_with(DESCRIBES) || ALL.iter().any(|a| a.0 == text)
}

/// Whether it does this and runs no program.
pub(crate) fn ends(text: &str) -> bool {
    let is = |a: Asks| !matches!(a, Asks::DryRun | Asks::Version { ends: false });
    text.starts_with("--describe-module") || text == "-d" || ALL.iter().any(|a| a.0 == text && is(a.1))
}

impl Jvm {
    /// Takes such an option. None: it is another.
    pub(crate) fn asked(&mut self, text: &str) -> Option<Result<(), String>> {
        if text == SOURCE {
            // The class path stays one, unlike with a module of the program's, and no property names the module.
            self.main = format!("jdk.compiler/com.sun.tools.javac.launcher.{}", self.version.source_launcher);
            self.asks.push(text.into());
            let done = self.option("--add-modules=ALL-DEFAULT");
            self.starts_otherwise();
            return Some(done);
        }
        if !asks(text) {
            return None;
        }
        self.asks.push(text.into());
        self.starts_otherwise();
        Some(Ok(()))
    }

    /// Whether it compiles a source file and runs that.
    pub(crate) fn runs_a_source_file(&self) -> bool {
        self.asks.iter().any(|a| a == SOURCE)
    }

    /// Whether it stops before the program runs.
    pub(crate) fn only_tries(&self) -> bool {
        self.asks.iter().any(|a| a == "--dry-run")
    }

    /// What tells of all that was asked, in the order of the `java` command, and whether that is all it does.
    pub(crate) fn tells_first(&mut self) -> (Vec<Ins>, bool) {
        let mut code = Vec::new();
        let all = self.asks.clone();
        let is = |a: &String| ALL.iter().find(|o| o.0 == a).map(|o| o.1);
        let of = |kind: fn(Asks) -> bool| all.iter().rev().find(|a| is(a).is_some_and(kind));
        let to = |a: &str| Const(!a.starts_with("--") as i64);
        let version = of(|a| matches!(a, Asks::Version { ends: true }));
        if let Some(a) = version.or_else(|| of(|a| matches!(a, Asks::Version { .. }))) {
            // Of 17's two, the one before a program adds an empty line.
            let print = if version.is_none() && self.version.has_println_of_version { "println" } else { "print" };
            let print = self.refer(call(STATICALLY, "java/lang/VersionProps", &format!("{print}(Z)V")));
            code.extend([to(a), print]);
            if version.is_some() {
                return (code, true);
            }
        }
        if of(|a| a == Asks::Modules).is_some() {
            code.push(self.refer(call(STATICALLY, HELPER, "listModules()V")));
            return (code, true);
        }
        if let Some(name) = all.iter().rev().find_map(|a| a.strip_prefix(DESCRIBES)) {
            let describe = self.refer(call(STATICALLY, HELPER, "describeModule(Ljava/lang/String;)V"));
            code.extend([self.refer(Ref::Text(name.into())), describe]);
            return (code, true);
        }
        if let Some(a) = of(|a| matches!(a, Asks::Help { .. })) {
            let of_x = is(a) == Some(Asks::Help { of_x: true });
            if !of_x {
                let begin = self.refer(call(STATICALLY, HELPER, "initHelpMessage(Ljava/lang/String;)V"));
                code.extend([self.refer(Ref::Text("java".into())), begin]);
            }
            let name = if of_x { "printXUsageMessage(Z)V" } else { "printHelpMessage(Z)V" };
            code.extend([to(a), self.refer(call(STATICALLY, HELPER, name))]);
            return (code, true);
        }
        (code, false)
    }
}
