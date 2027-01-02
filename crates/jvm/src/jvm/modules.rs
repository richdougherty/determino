//! What the JVM itself knows of modules (JVMS 5.3.6): which packages each has, what it reads and exports, and so which
//! classes may name which.
//!
//! The modules are the JDK's own work: its Java code (`ModuleBootstrap`) chooses them at the start, makes the `Module`
//! objects, and tells the JVM of each by native methods of `Module`. Reflection asks those objects; what is here is asked
//! only when an instruction names a class.
//!
//! All classes that the JDK's own loaders find are the same to the rest of this JVM. Which of those loaders a class of
//! the JDK has follows here from its module, as each module has one.

use crate::guest::Stop;
use crate::jvm::asks::asks;
use crate::jvm::assertions::is_of_assertions;
use crate::jvm::classfile::ClassFile;
use crate::jvm::intrinsics::Intrinsic;
use crate::jvm::launcher::bytes;
use crate::jvm::limits::is_of_memory;
use crate::jvm::link::{call, class_in, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::{package, plain, shown, stands_in, Piece};
use crate::jvm::native::files::{label, Code};
use crate::jvm::If as Is;
use crate::jvm::{Class, Do as Does, Element, Flavour, Ins, Jvm, Ref, Trouble, Ty};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::ops::Bound;
use Ins::*;

const MODULE: &str = "java/lang/Module";
const TEXT: &str = "Ljava/lang/String;";
const BASE: &str = "java.base";

/// Why the code of one module may not name a class of another.
enum Refusal {
    NotRead,
    /// This package, as in a class file.
    NotExported(String),
}

/// Whom a package is exported to.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Exported {
    all: bool,
    all_unnamed: bool,
    /// Modules by their objects, and those without a name by their loaders'.
    to: BTreeSet<i64>,
    unnamed: BTreeSet<i64>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Module {
    /// Its `Module`.
    object: i64,
    name: String,
    version: Option<String>,
    location: Option<String>,
    /// The object of its loader, or null.
    loader: i64,
    is_open: bool,
    /// As in `Exported`.
    reads: BTreeSet<i64>,
    reads_unnamed: BTreeSet<i64>,
    reads_all_unnamed: bool,
    exports: BTreeMap<String, Exported>,
}

/// The modules with names, and what is in them.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Table {
    all: Vec<Module>,
    by_object: BTreeMap<i64, u32>,
    /// By the loader's number, 0 for the JDK's own, and the package with slashes.
    #[serde(with = "crate::memory::pairs")]
    packages: BTreeMap<(u32, String), u32>,
    /// The module of what the first loader finds in no other.
    unnamed: i64,
}

/// What the JVM is told or asked, with its operands in this order.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Told {
    /// A module, whether it is open, its name, its version, its location, its loader.
    Defined,
    /// A module and a package that it has.
    Has,
    /// The first loader's module without a name.
    Unnamed,
    /// A module, another module, and the loader of that.
    Reads,
    ReadsAllUnnamed,
    /// A module, a package, another module, and the loader of that.
    Exports,
    /// A module and a package.
    ExportsToAll,
    ExportsToAllUnnamed,
    /// The module of a class. 1: that without a name of its loader, which that knows. Null if it is too early to say.
    Of,
    /// The loader of a class of the JDK's.
    LoaderOf,
    /// A loader of the JDK's own, and a class: does it find it?
    Finds,
    /// Where the package is from, if the first loader has found a class in it.
    Location,
    /// The packages that have a location: a line for each.
    Packages,
}

impl Told {
    /// How many operands.
    pub(crate) fn takes(self) -> usize {
        match self {
            Told::Defined => 6,
            Told::Exports => 4,
            Told::Reads => 3,
            Told::Has | Told::ExportsToAll | Told::ExportsToAllUnnamed | Told::Finds => 2,
            Told::Unnamed | Told::ReadsAllUnnamed | Told::Of | Told::LoaderOf | Told::Location => 1,
            Told::Packages => 0,
        }
    }
}

impl Table {
    /// The objects that the JVM holds: each module, and its loader or null.
    pub(crate) fn objects(&self) -> impl Iterator<Item = (i64, i64)> + '_ {
        self.all.iter().map(|m| (m.object, m.loader)).chain([(self.unnamed, 0)])
    }

    /// A line for each module.
    pub(crate) fn shown(&self) -> String {
        let line = |m: &Module| {
            let all = m.exports.values().filter(|e| e.all).count();
            let version = m.version.as_ref().map_or(String::new(), |v| format!("@{v}"));
            let (open, reads) = (if m.is_open { "open " } else { "" }, m.reads.len());
            let some = m.exports.len() - all;
            format!("{open}module {}{version}: exports {all} packages to all, {some} to some, reads {reads}\n", m.name)
        };
        self.all.iter().map(line).collect()
    }

    fn named(&mut self, object: i64) -> Option<&mut Module> {
        self.all.get_mut(*self.by_object.get(&object)? as usize)
    }
}

/// The options of `java` for modules, and the properties that tell the JDK's code of them.
const OPTIONS: [(&str, &str); 5] = [
    ("--add-exports=", "jdk.module.addexports"),
    ("--add-opens=", "jdk.module.addopens"),
    ("--add-reads=", "jdk.module.addreads"),
    ("--add-modules=", "jdk.module.addmods"),
    ("--enable-native-access=", "jdk.module.enable.native.access"),
];

/// What happens when a module without that access calls native code: from JDK 24 on, whose code reads the property.
const ILLEGAL_NATIVE: (&str, &str) = ("--illegal-native-access=", "jdk.module.illegal.native.access");

/// What happens when a final field of an object is set by reflection, and which modules may do it without a word:
/// from JDK 26 on, whose code reads the properties.
const FINAL_MUTATION: (&str, &str) = ("--illegal-final-field-mutation=", "jdk.module.illegal.final.field.mutation");
const MUTATES_FINALS: (&str, &str) = ("--enable-final-field-mutation=", "jdk.module.enable.final.field.mutation");

/// Such ones of which the last counts.
const LAST_COUNTS: [(&str, &str); 2] =
    [("--limit-modules=", "jdk.module.limitmods"), ("--upgrade-module-path=", "jdk.module.upgrade.path")];

/// Classes for a module: `--patch-module=NAME=PATH`.
const PATCHES: (&str, &str) = ("--patch-module=", "jdk.module.patch");

/// Where a program's modules are, and which of them has the main class: `--module=NAME/CLASS`.
const MODULE_PATH: &str = "--module-path=";
const PATH_PROPERTY: &str = "jdk.module.path";
const MAIN_MODULE: &str = "--module=";
const MAIN_PROPERTY: &str = "jdk.module.main";

/// Whether a program's classes are verified: so it is if nobody says anything. HotSpot wants the last before the others.
const VERIFIES: [&str; 3] =
    ["-XX:-BytecodeVerificationRemote", "-XX:+BytecodeVerificationRemote", "-XX:+UnlockDiagnosticVMOptions"];

const PREVIEW: &str = "--enable-preview";

/// Who asks for these finds them among the options that were given.
const PLAIN: [&str; 3] = [
    "-XX:+EnableDynamicAgentLoading",
    "-XX:+ShowCodeDetailsInExceptionMessages",
    "-XX:-ShowCodeDetailsInExceptionMessages",
];

/// Whether the letters of a String take one byte each if none needs more.
const STRINGS: [&str; 2] = ["-XX:-CompactStrings", "-XX:+CompactStrings"];

/// Whether finalizers run: from JDK 18 on.
const FINALIZATION: [&str; 2] = ["--finalization=disabled", "--finalization=enabled"];

/// Whether `@Contended` counts in the JDK's classes alone.
const RESTRICTS: [&str; 2] = ["-XX:-RestrictContended", "-XX:+RestrictContended"];

const COMPACT: [&str; 2] = ["-XX:-UseCompactObjectHeaders", "-XX:+UseCompactObjectHeaders"];

/// Whether a monitor can be kept for the thread that takes it. And whether the interpreter asks the JVM for every monitor.
const BIASES: [&str; 2] = ["-XX:-UseBiasedLocking", "-XX:+UseBiasedLocking"];
const HEAVY: [&str; 2] = ["-XX:-UseHeavyMonitors", "-XX:+UseHeavyMonitors"];

/// Intrinsics that are off, by the names HotSpot has for them: `-XX:DisableIntrinsic=_dcbrt,_dsqrt`.
const DISABLES: &str = "-XX:DisableIntrinsic=";
const DIAGNOSTIC: &str = "-XX:+UnlockDiagnosticVMOptions";
const EXPERIMENTAL: &str = "-XX:+UnlockExperimentalVMOptions";

/// Whether HotSpot lays a value object out inside what holds it: on JDK 28, and each is on unless somebody says no. Here
/// none ever is, and a program sees that only where a value that isn't atomic is laid out so: a read that races with
/// writes can then have parts of two of them. So the two options for those are taken only where they say no. The last
/// two are experimental options, the others diagnostic ones.
const FLATTENS: [&str; 6] = [
    "UseArrayFlattening",
    "UseFieldFlattening",
    "UseNullableAtomicValueFlattening",
    "UseNullableNonAtomicValueFlattening",
    "UseNullFreeAtomicValueFlattening",
    "UseNullFreeNonAtomicValueFlattening",
];

/// The name of such an option, and whether it says yes.
fn flattens(text: &str) -> Option<(&'static str, bool)> {
    let (way, name) = text.strip_prefix("-XX:")?.split_at_checked(1)?;
    let name = FLATTENS.iter().find(|f| **f == name)?;
    matches!(way, "+" | "-").then_some((*name, way == "+"))
}

/// What HotSpot writes about itself is not modelled, so that nothing is lost by switching it off: `-Xlog:disable`, or
/// `-Xlog:aot=off`. The tags that are known here, each of which HotSpot writes about by itself, with `*` for all that
/// goes with it; `aot` is one from JDK 24 on. Of another, or of several at once, HotSpot may print a warning.
const LOGS: &str = "-Xlog:";
const LOG_TAGS: [&str; 5] = ["all", "cds", "class", "gc", "safepoint"];
const LOGS_AOT: &str = "aot";

/// Is it one of them, one of assertions, one that says whether classes are verified or an intrinsic is on, or a system property, `-Dname=value`?
pub fn is_option(text: &str) -> bool {
    text.starts_with("-D")
        || VERIFIES.contains(&text)
        || is_of_assertions(text)
        || Intrinsic::of_option(text).is_some()
        || text.starts_with("-javaagent:")
        || text == PREVIEW
        || PLAIN.contains(&text)
        || COMPACT.contains(&text)
        || BIASES.contains(&text)
        || HEAVY.contains(&text)
        || RESTRICTS.contains(&text)
        || STRINGS.contains(&text)
        || FINALIZATION.contains(&text)
        || text.starts_with(DISABLES)
        || text.starts_with(LOGS)
        || flattens(text).is_some()
        || is_of_memory(text)
        || asks(text)
        || crate::jvm::vectors::is_of_vectors(text)
        || [MODULE_PATH, MAIN_MODULE, ILLEGAL_NATIVE.0, FINAL_MUTATION.0, MUTATES_FINALS.0]
            .iter()
            .any(|o| text.starts_with(o))
        || OPTIONS.iter().chain(&LAST_COUNTS).chain([&PATCHES]).any(|o| text.starts_with(o.0))
}

impl Jvm {
    /// Gives it such an option, before it starts. The JDK's code finds what is wrong in one.
    pub fn option(&mut self, text: &str) -> Result<(), String> {
        match self.flavour {
            Flavour::Art if !crate::jvm::android::is_androids_option(text) => {
                return Err(format!("not an option that is modelled for Android's runtime: {text}"));
            }
            Flavour::Art | Flavour::HotSpot | Flavour::OpenJ9 => {}
        }
        if let Some(property) = text.strip_prefix("-D") {
            let (name, value) = property.split_once('=').unwrap_or((property, ""));
            // HotSpot keeps these for its own use, and says so in a warning.
            if name.is_empty() || name.starts_with("jdk.module.") {
                return Err(format!("not a property that a program can be given: {text}"));
            }
            self.options.push((name.into(), value.into()));
            self.given.push(text.into());
            return Ok(());
        }
        if let Some(done) = self.asked(text) {
            return done;
        }
        if VERIFIES.contains(&text) {
            // OpenJ9 takes them, and does nothing about them.
            match self.flavour {
                Flavour::HotSpot => {
                    self.choices.verifies = text != VERIFIES[0] && (self.choices.verifies || text == VERIFIES[1]);
                }
                Flavour::OpenJ9 | Flavour::Art => {}
            }
            self.given.push(text.into());
            return Ok(());
        }
        if let Some(names) = text.strip_prefix(DISABLES) {
            return self.disables(text, names);
        }
        if let Some((name, is_on)) = flattens(text) {
            return self.option_of_flattening(text, name, is_on);
        }
        if let Some(what) = text.strip_prefix(LOGS) {
            return self.option_of_logs(text, what);
        }
        if let Some((i, way)) = Intrinsic::of_option(text) {
            self.has_intrinsic(Some(i), way);
            self.given.push(text.into());
            return Ok(());
        }
        if text == PREVIEW {
            self.choices.previews = true;
            self.given.push(text.into());
            return Ok(());
        }
        if PLAIN.contains(&text) {
            self.given.push(text.into());
            return Ok(());
        }
        if STRINGS.contains(&text) {
            self.choices.compact_strings = text == STRINGS[1];
            self.given.push(text.into());
            return Ok(());
        }
        if FINALIZATION.contains(&text) && self.version.has_finalization_option {
            self.choices.finalization = text == FINALIZATION[1];
            self.given.push(text.into());
            return Ok(());
        }
        if RESTRICTS.contains(&text) {
            self.choices.contended_in_programs = text == RESTRICTS[0];
            self.given.push(text.into());
            return Ok(());
        }
        if COMPACT.contains(&text) {
            let is_not_hotspot = match self.flavour {
                Flavour::OpenJ9 | Flavour::Art => true,
                Flavour::HotSpot => false,
            };
            if is_not_hotspot || self.version.compact_headers.is_none() {
                return Err(format!("not an option that this JVM has: {text}"));
            }
            self.choices.compact_headers = text == COMPACT[1];
            self.given.push(text.into());
            return Ok(());
        }
        if BIASES.contains(&text) || HEAVY.contains(&text) {
            return self.option_of_monitors(text);
        }
        if let Some(agent) = text.strip_prefix("-javaagent:") {
            self.has_agent(agent);
            self.given.push(text.into());
            return Ok(());
        }
        if let Some(done) = self.memory_option(text).or_else(|| self.vector_option(text)) {
            self.given.push(text.into());
            return done;
        }
        if let Some(path) = text.strip_prefix(MODULE_PATH) {
            self.options.push((PATH_PROPERTY.into(), path.into()));
            self.given.push(text.into());
            // Its classes are found by the loader's own code.
            self.java_loads = true;
            self.starts_otherwise();
            return Ok(());
        }
        if let Some((begins, property)) = LAST_COUNTS.iter().find(|o| text.starts_with(o.0)) {
            self.options.push(((*property).into(), text[begins.len()..].into()));
            self.given.push(text.into());
            return Ok(());
        }
        let patched = text.strip_prefix(PATCHES.0).and_then(|t| t.split('=').next());
        if patched.is_some_and(|m| m.starts_with("java.") || m.starts_with("jdk.")) {
            return Err(format!("not modelled: other classes for a module of the JDK's: {text}"));
        }
        if let Some(way) = text.strip_prefix(ILLEGAL_NATIVE.0).filter(|_| self.version.has_illegal_native_access) {
            self.options.push((ILLEGAL_NATIVE.1.into(), way.into()));
            self.given.push(text.into());
            return Ok(());
        }
        if let Some(way) = text.strip_prefix(FINAL_MUTATION.0).filter(|_| self.version.has_final_mutation_options) {
            self.options.push((FINAL_MUTATION.1.into(), way.into()));
            self.given.push(text.into());
            return Ok(());
        }
        if let Some(modules) = text.strip_prefix(MUTATES_FINALS.0).filter(|_| self.version.has_final_mutation_options) {
            let n = self.options.iter().filter(|o| o.0.starts_with(MUTATES_FINALS.1)).count();
            self.options.push((format!("{}.{n}", MUTATES_FINALS.1), modules.into()));
            self.given.push(text.into());
            return Ok(());
        }
        if let Some(main) = text.strip_prefix(MAIN_MODULE) {
            self.is_module(main);
            return Ok(());
        }
        let kilobytes = text.strip_prefix("-XX:ThreadStackSize=").map(|n| format!("{n}k"));
        if let Some(size) = text.strip_prefix("-Xss").or(kilobytes.as_deref()) {
            self.has_stacks_of(bytes(size).ok_or(format!("Invalid thread stack size: {text}"))?)?;
            self.given.push(text.into());
            return Ok(());
        }
        if is_of_assertions(text) {
            self.choices.asserts.option(text);
            self.given.push(text.into());
            return Ok(());
        }
        let (begins, property) = OPTIONS
            .iter()
            .chain([&PATCHES])
            .find(|o| text.starts_with(o.0))
            .ok_or(format!("not modelled, or not an option of this JVM: {text}"))?;
        let n = self.options.iter().filter(|o| o.0.starts_with(property)).count();
        self.options.push((format!("{property}.{n}"), text[begins.len()..].into()));
        self.given.push(text.into());
        Ok(())
    }

    /// Whether an option was given that lets the ones after it be of that kind.
    fn unlocked(&self, by: &str, text: &str) -> Result<(), String> {
        match self.given.iter().any(|g| g == by) {
            true => Ok(()),
            false => Err(format!("an option that HotSpot takes only after {by}: {text}")),
        }
    }

    /// Each of the names is off from the start. HotSpot refuses a name that it doesn't know; one that only HotSpot knows
    /// isn't modelled. OpenJ9 doesn't look at the option, and Android has none like it.
    fn disables(&mut self, text: &str, names: &str) -> Result<(), String> {
        match self.flavour {
            Flavour::HotSpot => self.unlocked(DIAGNOSTIC, text)?,
            Flavour::OpenJ9 => {
                self.given.push(text.into());
                return Ok(());
            }
            Flavour::Art => return Err(format!("not an option that this JVM has: {text}")),
        }
        let names: Vec<&str> = names.split([',', ' ', '\n']).filter(|n| !n.is_empty()).collect();
        let found = |n: &&str| Intrinsic::of_option(&format!("{DISABLES}{n}"));
        if let Some(unknown) = names.iter().find(|n| found(n).is_none()) {
            return Err(format!("not modelled, or none that HotSpot has: the intrinsic {unknown}: {text}"));
        }
        for (i, way) in names.iter().filter_map(found) {
            self.has_intrinsic(Some(i), way);
        }
        self.given.push(text.into());
        Ok(())
    }

    /// No value object is laid out inside what holds it. A program can tell only of a value that isn't atomic, which
    /// HotSpot then reads and writes in parts: the option that asks for that stops. The others are taken either way.
    fn option_of_flattening(&mut self, text: &str, name: &str, is_on: bool) -> Result<(), String> {
        if self.flavour != Flavour::HotSpot || !self.version.has_value_classes {
            return Err(format!("not an option that this JVM has: {text}"));
        }
        let is_experimental = name.starts_with("UseNullFree");
        self.unlocked(if is_experimental { EXPERIMENTAL } else { DIAGNOSTIC }, text)?;
        if is_on && name.contains("NonAtomic") {
            return Err(format!("not modelled: values that aren't atomic laid out inside what holds them: {text}"));
        }
        self.given.push(text.into());
        Ok(())
    }

    /// Nothing of what HotSpot would write is written, so that only what switches it off is taken.
    fn option_of_logs(&mut self, text: &str, what: &str) -> Result<(), String> {
        if self.flavour != Flavour::HotSpot {
            return Err(format!("not modelled, or not an option of this JVM: {text}"));
        }
        let known = |tag: &str| LOG_TAGS.contains(&tag) || (tag == LOGS_AOT && self.version.logs_aot);
        let is_off =
            |one: &str| one.strip_suffix("=off").is_some_and(|tag| known(tag.strip_suffix('*').unwrap_or(tag)));
        if what != "disable" && !what.split(',').all(is_off) {
            return Err(format!("not modelled, or not what this JVM can write about: {text}"));
        }
        self.given.push(text.into());
        Ok(())
    }

    /// On x86 the JVM takes a monitor by the same instruction as its interpreter does, so that one of the two changes nothing
    /// but that no monitor is kept for a thread.
    fn option_of_monitors(&mut self, text: &str) -> Result<(), String> {
        let is_not_hotspot = match self.flavour {
            Flavour::OpenJ9 | Flavour::Art => true,
            Flavour::HotSpot => false,
        };
        if is_not_hotspot || !self.version.can_bias_monitors {
            return Err(format!("not an option that this JVM has: {text}"));
        }
        let is_on = text == BIASES[1] || text == HEAVY[1];
        if is_on && !matches!(self.architecture.as_str(), "amd64" | "i386") {
            return Err(format!("not modelled but for x86: {text}"));
        }
        match BIASES.contains(&text) {
            true => self.choices.biases_monitors = is_on,
            false => self.choices.has_heavy_monitors = is_on,
        }
        self.given.push(text.into());
        Ok(())
    }

    /// HotSpot's biased locking is on.
    pub fn biases_monitors(&self) -> bool {
        self.choices.biases_monitors && !self.choices.has_heavy_monitors
    }

    /// Its main class is one of a module, which is found on the class path that it had if no module path was said.
    pub(crate) fn is_module(&mut self, main: &str) {
        if !self.has_module_path() {
            // As the JDK's code reads it: on Windows with semicolons, and names of its kind.
            let separator = if self.system.is_windows() { ";" } else { ":" };
            let path: Vec<_> = self.class_path.split(':').map(|p| self.absolute(p)).collect();
            let path = path.join(separator);
            self.class_path.clear();
            self.options.push((PATH_PROPERTY.into(), path.clone()));
            self.given.push(format!("{MODULE_PATH}{path}"));
        }
        let module = main.split('/').next().unwrap_or_default();
        self.options.push((MAIN_PROPERTY.into(), module.into()));
        self.main = main.into();
        self.starts_otherwise();
    }

    /// Whether there are modules of the program's.
    pub(crate) fn has_module_path(&self) -> bool {
        self.options.iter().any(|o| o.0 == PATH_PROPERTY)
    }

    pub(crate) fn has_main_module(&self) -> bool {
        self.options.iter().any(|o| o.0 == MAIN_PROPERTY) || self.runs_a_source_file()
    }

    /// The class whose place an array or a class made for a lambda has. None: it is of a primitive.
    fn bottom(&self, name: &str) -> Option<String> {
        let of = name.trim_start_matches('[');
        let of = match of.len() < name.len() {
            true if of.len() == 1 => return None,
            true => class_in(of),
            false => of,
        };
        Some(stands_in(of))
    }

    /// The module with a name that a class is in.
    fn module_of(&self, c: u32) -> Option<&Module> {
        let k = &self.classes[c as usize];
        let is_primitive = k.above.is_none() && k.file.is_none() && !k.name.starts_with('[');
        let name = self.bottom(&k.name).filter(|_| !is_primitive);
        let Some(name) = name else { return self.modules.all.iter().find(|m| m.name == BASE) };
        let of = package(&name);
        let (of, loader) = of.split_once("//")?;
        let key = (loader.parse().unwrap_or(0), of.to_string());
        self.modules.all.get(*self.modules.packages.get(&key)? as usize)
    }

    /// The objects of the module that a loader's class of this name is in and of its loader, or null.
    pub(crate) fn module_with(&self, class: &str, loader: u32) -> (i64, i64) {
        let of = class.rsplit_once('/').map_or("", |c| c.0).to_string();
        self.modules.packages.get(&(loader, of)).map_or((0, 0), |m| {
            let m = &self.modules.all[*m as usize];
            (m.object, m.loader)
        })
    }

    /// The object of the named module that a class is in, or 0.
    pub fn module_told(&self, class: u32) -> i64 {
        self.module_of(class).map_or(0, |m| m.object)
    }

    /// The object of the loader that a class of the JDK's own has.
    pub(crate) fn loader_of_module(&self, c: u32) -> i64 {
        self.module_of(c).map_or(0, |m| m.loader)
    }

    /// For a trace: the module's name and its version.
    pub(crate) fn module_names(&self, c: u32) -> (Option<String>, Option<String>) {
        self.module_of(c).map_or((None, None), |m| (Some(m.name.clone()), m.version.clone()))
    }

    /// A class's module as HotSpot's messages have it: with its version, if that says something.
    pub(crate) fn module_shown(&self, c: u32) -> String {
        let Some(m) = self.module_of(c) else { return "unnamed module".into() };
        let of_jdk = |begins: &str| m.location.as_ref().is_some_and(|l| l.starts_with(begins));
        let builtin = m.loader == 0 || self.is_builtin(m.loader);
        let base = self.modules.all.iter().find(|m| m.name == BASE).and_then(|m| m.version.as_ref());
        match &m.version {
            Some(v) if !(builtin && (of_jdk("jrt:/java.") || of_jdk("jrt:/jdk.") && base == Some(v))) => {
                format!("module {}@{v}", m.name)
            }
            _ => format!("module {}", m.name),
        }
    }

    /// Why a class may not name a public one of another package: what the modules say to it. None: it may.
    pub(crate) fn module_refuses(&mut self, caller: u32, c: u32) -> Option<Vec<Piece>> {
        let mirrors = [caller, c].map(|c| self.mirror(c));
        let refusal = self.refusal(caller, c)?;
        let (from, to) = (self.module_of(caller), self.module_of(c));
        match self.flavour {
            Flavour::OpenJ9 => {
                let [a, b] = [caller, c].map(|c| plain(&self.classes[c as usize].name));
                // It shows where it keeps the one without a name; here that is nowhere.
                let is =
                    |m: Option<&Module>| m.map_or("unnamed module 0x0000000000000000".to_string(), |m| m.name.clone());
                let (from, to) = (is(from), is(to));
                let why = match refusal {
                    Refusal::NotRead => format!("module {from} does not read module {to}"),
                    Refusal::NotExported(name) => {
                        format!("module {to} does not export package {name} to module {from}")
                    }
                };
                return Some(vec![Piece::Text(format!(
                    "Class {a}({from}) can not access class {b}({to}) because {why}"
                ))]);
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let shown_class = |c: u32| shown(&self.classes[c as usize].name);
        let (a, b) = (shown_class(caller), shown_class(c));
        // The one without a name is shown by its identity hash.
        let is = |m: Option<&Module>, c: u32| match m {
            Some(m) => vec![Piece::Text(format!("module {}", m.name))],
            None => vec![Piece::Text("unnamed module @0x".into()), Piece::ModuleHash(mirrors[(c != caller) as usize])],
        };
        let named = |m: Option<&Module>| m.map_or("", |m| &m.name).to_string();
        let mut says = vec![Piece::Text(format!("class {a} (in "))];
        says.extend(is(from, caller));
        says.push(Piece::Text(format!(") cannot access class {b} (in ")));
        says.extend(is(to, c));
        says.push(Piece::Text(") because ".into()));
        match refusal {
            Refusal::NotRead => {
                says.push(Piece::Text(format!("module {} does not read ", named(from))));
                says.extend(is(to, c));
            }
            Refusal::NotExported(name) => {
                let text = format!("module {} does not export {} to ", named(to), name.replace('/', "."));
                says.push(Piece::Text(text));
                says.extend(is(from, caller));
            }
        }
        Some(says)
    }

    fn refusal(&self, caller: u32, c: u32) -> Option<Refusal> {
        let (from, to) = (self.module_of(caller), self.module_of(c));
        if from.map(|m| m.object) == to.map(|m| m.object) {
            // Without a name each reads all others.
            return None;
        }
        if let Some(f) = from {
            let reads = match to {
                Some(t) => t.name == BASE || f.reads.contains(&t.object),
                None => f.reads_all_unnamed || f.reads_unnamed.contains(&self.loader_key(c)),
            };
            if !reads {
                return Some(Refusal::NotRead);
            }
        }
        let to = to?;
        let name = package(&self.bottom(&self.classes[c as usize].name)?);
        let name = name.split("//").next().unwrap_or_default();
        let exported = to.exports.get(name).is_some_and(|e| {
            e.all
                || match from {
                    Some(f) => e.to.contains(&f.object),
                    None => e.all_unnamed || e.unnamed.contains(&self.loader_key(caller)),
                }
        });
        (!to.is_open && !exported).then(|| Refusal::NotExported(name.into()))
    }

    /// Which loader a class has: 0 for the first, -1 for the program's own one, else its object.
    pub(crate) fn loader_key(&self, c: u32) -> i64 {
        let name = &self.classes[c as usize].name;
        match self.loader_object(name) {
            0 if self.module_of(c).is_some() => self.loader_of_module(c),
            0 => -(self.is_programs(name) as i64),
            loader => self.key_of(loader),
        }
    }

    /// Whether a class came with the JDK, and is no program's.
    pub(crate) fn is_jdks(&self, c: u32) -> bool {
        match self.module_of(c) {
            Some(m) => m.location.as_ref().is_none_or(|l| l.starts_with("jrt:/")),
            None => self.loader_key(c) == 0,
        }
    }

    pub(crate) fn key_of(&self, loader: i64) -> i64 {
        if self.is_app(loader) {
            -1
        } else {
            loader
        }
    }

    pub(crate) fn told_of_modules(&mut self, about: Told, on: &[i64]) -> Result<Option<i64>, Trouble> {
        let text = |j: &Jvm, i: usize| j.literal(on[i]).map(|t| t.to_string());
        let slashes = |j: &Jvm, i: usize| text(j, i).map(|t| t.replace('.', "/"));
        let throws = |class: &'static str, says: String| Err(Trouble::Throw(class, Some(says)));
        match about {
            Told::Defined => {
                let optional = |j: &Jvm, i: usize| if on[i] == 0 { Ok(None) } else { text(j, i).map(Some) };
                let (name, loader) = (text(self, 2)?, on[5]);
                if self.modules.all.iter().any(|m| m.name == name && m.loader == loader) {
                    return match self.flavour {
                        Flavour::HotSpot | Flavour::Art => throws(STATE, format!("Module {name} is already defined")),
                        Flavour::OpenJ9 => throws(ARGUMENT, "The module has already been defined".into()),
                    };
                }
                let (version, location) = (optional(self, 3)?, optional(self, 4)?);
                let next = self.modules.all.len() as u32;
                self.modules.by_object.insert(on[0], next);
                self.modules.all.push(Module {
                    object: on[0],
                    name,
                    version,
                    location,
                    loader,
                    is_open: on[1] != 0,
                    reads: BTreeSet::new(),
                    reads_unnamed: BTreeSet::new(),
                    reads_all_unnamed: false,
                    exports: BTreeMap::new(),
                });
            }
            Told::Has => {
                let name = slashes(self, 1)?;
                let m = *self.modules.by_object.get(&on[0]).ok_or(Stop("a package of no module".into()))?;
                let loader = self.modules.all[m as usize].loader;
                let is_java = name == "java" || name.starts_with("java/");
                let is_java = is_java && loader != 0 && !self.is_platforms(loader);
                let is_openj9 = match self.flavour {
                    Flavour::OpenJ9 => true,
                    Flavour::HotSpot | Flavour::Art => false,
                };
                if is_java && is_openj9 {
                    let says = "Only bootstrap or platform classloader can define package java or java.*.";
                    return throws(ARGUMENT, says.into());
                }
                if is_java {
                    let why = format!(" tried to define prohibited package name: {}", name.replace('/', "."));
                    let says = vec![
                        Piece::Text("Class loader (instance of): ".into()),
                        Piece::Loader(loader),
                        Piece::Text(why),
                    ];
                    return Err(Trouble::Do(self.throws(ARGUMENT, "define such a package", says)));
                }
                let mut keys = vec![self.number_of_loader(loader)?];
                if loader == 0 || self.is_builtin(loader) {
                    keys = [0, keys[0]].into_iter().collect::<BTreeSet<_>>().into_iter().collect();
                }
                // HotSpot knows the packages of all classes that a loader has defined.
                let is_hotspot = match self.flavour {
                    Flavour::HotSpot => true,
                    Flavour::OpenJ9 | Flavour::Art => false,
                };
                if is_hotspot
                    && loader != 0
                    && !keys.iter().any(|k| self.modules.packages.contains_key(&(*k, name.clone())))
                {
                    let is_app = self.is_app(loader);
                    let is_there = |k: &Class| {
                        // What the JVM loads itself for the program has no loader's number.
                        let is_its = |f: &ClassFile| match f.loader {
                            0 => is_app && f.program,
                            n => keys.contains(&n) && self.loader_object(&k.name) == loader,
                        };
                        k.file.as_ref().is_some_and(|f| is_its(f))
                            && package(&k.name).split("//").next() == Some(name.as_str())
                    };
                    if self.classes.iter().any(is_there) {
                        let m = &self.modules.all[m as usize].name;
                        let why = "is already in the unnamed module defined to the class loader";
                        return throws(STATE, format!("Package {name} for module {m} {why}"));
                    }
                }
                for key in keys {
                    if let Some(other) = self.modules.packages.insert((key, name.clone()), m).filter(|o| *o != m) {
                        self.modules.packages.insert((key, name.clone()), other);
                        match self.flavour {
                            Flavour::OpenJ9 => {
                                return throws(ARGUMENT, "The list contains duplicate packages".into());
                            }
                            Flavour::HotSpot | Flavour::Art => {}
                        }
                        let [m, other] = [m, other].map(|m| &self.modules.all[m as usize].name);
                        let why = format!("is already in another module, {other}, defined to the class loader");
                        return throws(STATE, format!("Package {name} for module {m} {why}"));
                    }
                }
            }
            Told::Unnamed => self.modules.unnamed = on[0],
            Told::Reads | Told::ReadsAllUnnamed => {
                let named = about == Told::Reads && self.modules.by_object.contains_key(&on[1]);
                let key = if about == Told::Reads { self.key_of(on[2]) } else { 0 };
                if let Some(m) = self.modules.named(on[0]) {
                    match about {
                        Told::ReadsAllUnnamed => m.reads_all_unnamed = true,
                        _ if named => _ = m.reads.insert(on[1]),
                        _ => _ = m.reads_unnamed.insert(key),
                    }
                }
            }
            Told::Exports | Told::ExportsToAll | Told::ExportsToAllUnnamed => {
                let name = slashes(self, 1)?;
                let named = about == Told::Exports && self.modules.by_object.contains_key(&on[2]);
                let key = if about == Told::Exports { self.key_of(on[3]) } else { 0 };
                let Some(m) = self.modules.named(on[0]).filter(|m| !m.is_open) else { return Ok(None) };
                let e = m.exports.entry(name).or_default();
                match about {
                    Told::ExportsToAll => e.all = true,
                    Told::ExportsToAllUnnamed => e.all_unnamed = true,
                    _ if named => _ = e.to.insert(on[2]),
                    _ => _ = e.unnamed.insert(key),
                }
            }
            Told::Of => {
                let c = self.mirrored(on[0])?;
                if let Some(m) = self.module_of(c) {
                    return Ok(Some(m.object));
                }
                // The first classes are asked before the JDK has said what is where.
                return Ok(Some(match self.loader_key(c) {
                    0 if self.modules.all.is_empty() => 0,
                    0 => self.modules.unnamed,
                    _ => 1,
                }));
            }
            Told::LoaderOf => return Ok(Some(self.loader_of_module(self.mirrored(on[0])?))),
            Told::Finds => {
                let c = self.mirrored(on[1])?;
                let finds = match on[0] {
                    0 => self.loader_key(c) == 0,
                    // Of the JDK's, each but the first finds those of all: they ask one another.
                    l => self.is_app(l) || !self.is_programs(&self.classes[c as usize].name),
                };
                return Ok(Some(finds as i64));
            }
            Told::Location | Told::Packages => return Err(Stop("the place of a package is a text".into()).into()),
        }
        Ok(None)
    }

    /// Where the JDK's package of this name is from, once its loader, the first, has found a class in it.
    pub(crate) fn package_location(&self, name: &str) -> Option<String> {
        let m = self.modules.packages.get(&(0, name.to_string())).map(|m| &self.modules.all[*m as usize])?;
        let begins = format!("{name}/");
        let mut classes = self
            .class_names
            .range::<str, _>((Bound::Included(&*begins), Bound::Unbounded))
            .map(|c| c.0)
            .take_while(|c| c.starts_with(&begins));
        let found = m.loader == 0 && classes.any(|c| !c[begins.len()..].contains('/'));
        m.location.clone().filter(|_| found)
    }

    pub(crate) fn located_packages(&self) -> String {
        let all = self.modules.packages.keys().filter(|p| p.0 == 0 && self.package_location(&p.1).is_some());
        all.map(|p| &*p.1).collect::<Vec<_>>().join("\n")
    }

    pub(crate) fn modules_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let hears = self.hearing();
        Some(match (class, method.split('(').next()?) {
            (MODULE, "defineModule0") => {
                let (name, loader) =
                    (self.get(MODULE, "name", TEXT), self.get(MODULE, "loader", "Ljava/lang/ClassLoader;"));
                let mut code = Code::new(&[]);
                for (i, l) in [(2, label(0)), (3, label(1))] {
                    code.add(&[Local(i), If(Is::Eq, l), Local(i), hears, SetLocal(i)]);
                    code.mark(i as u32 - 2);
                }
                code.add(&[Local(0), Local(1), Local(0), name, hears, Local(2), Local(3), Local(0), loader]);
                code.add(&[Modules(Told::Defined), Const(0), SetLocal(5)]).mark(2);
                code.add(&[Local(5), Local(4), Length, IfTwo(Is::Ge, label(3)), Local(0), Local(4)]);
                code.add(&[Local(5), GetElement(Element::Reference)]);
                code.add(&[self.refer(Ref::Cast("java/lang/String".into())), hears]);
                code.add(&[Modules(Told::Has), Inc(5, 1), Goto(label(2))]).mark(3).add(&[Return]).end()
            }
            (MODULE, "addReads0") => {
                let loader = self.get(MODULE, "loader", "Ljava/lang/ClassLoader;");
                let mut code = Code::new(&[Local(1), If(Is::Eq, label(0)), Local(0), Local(1), Local(1), loader]);
                code.add(&[Modules(Told::Reads), Return]).mark(0);
                code.add(&[Local(0), Modules(Told::ReadsAllUnnamed), Return]).end()
            }
            (MODULE, "addExports0") => {
                let loader = self.get(MODULE, "loader", "Ljava/lang/ClassLoader;");
                vec![Local(0), Local(1), hears, Local(2), Local(2), loader, Modules(Told::Exports), Return]
            }
            (MODULE, "addExportsToAll0") => vec![Local(0), Local(1), hears, Modules(Told::ExportsToAll), Return],
            (MODULE, "addExportsToAllUnnamed0") => {
                vec![Local(0), Local(1), hears, Modules(Told::ExportsToAllUnnamed), Return]
            }
            ("jdk/internal/loader/BootLoader", "setBootLoaderUnnamedModule0") => {
                vec![Local(0), Modules(Told::Unnamed), Return]
            }
            ("jdk/internal/loader/BootLoader", "getSystemPackageLocation") => {
                vec![Local(0), hears, Modules(Told::Location), ReturnValue]
            }
            ("jdk/internal/loader/BootLoader", "getSystemPackageNames") => {
                let split = self.refer(call(VIRTUAL, "java/lang/String", &format!("split({TEXT})[{TEXT}")));
                vec![Modules(Told::Packages), self.refer(Ref::Text("\n".into())), split, ReturnValue]
            }
            // It reads a field that the JVM would have filled.
            ("java/lang/Class", "getModule") => {
                let loader = self.refer(call(VIRTUAL, class, "getClassLoader0()Ljava/lang/ClassLoader;"));
                let unnamed = "getUnnamedModule()Ljava/lang/Module;";
                let unnamed = self.refer(call(VIRTUAL, "java/lang/ClassLoader", unnamed));
                let mut code = Code::new(&[Local(0), Modules(Told::Of), Dup(1, 0), Const(1)]);
                code.add(&[IfTwo(Is::Eq, label(0)), ReturnValue]).mark(0);
                code.add(&[Pop(1), Local(0), loader, unnamed, ReturnValue]).end()
            }
            // The files of the JDK's modules are on the disk too, under `/jdk/modules`: that is less work than what reads them
            // from its one file, which only a list of all goes through.
            (READER, "containsImageLocation") => {
                let mut code = Code::new(&self.is_path_in_module());
                code.add(&[If(Is::Ne, label(0)), Const(0), ReturnValue]).mark(0).add(&self.path_in_module());
                code.add(&[SetLocal(2)]).add(&self.file_at(2, "isFile()Z")).add(&[ReturnValue]).end()
            }
            (READER, "read" | "open") => {
                const OPTIONAL: &str = "java/util/Optional";
                const BUFFER: &str = "java/nio/ByteBuffer";
                const STREAM: &str = "java/io/ByteArrayInputStream";
                let of = "of(Ljava/lang/Object;)Ljava/util/Optional;";
                let some = self.refer(call(STATICALLY, OPTIONAL, of));
                let none = self.refer(call(STATICALLY, OPTIONAL, "empty()Ljava/util/Optional;"));
                let all = self.refer(call(VIRTUAL, "java/io/InputStream", "readAllBytes()[B"));
                let mut code = Code::new(&self.is_path_in_module());
                code.add(&[If(Is::Eq, label(0))]).add(&self.path_in_module());
                code.add(&[SetLocal(2)]).add(&self.file_at(2, "isFile()Z")).add(&[If(Is::Eq, label(0))]);
                let close = self.refer(call(VIRTUAL, "java/io/InputStream", "close()V"));
                code.add(&self.stream_of(2)).add(&[Dup(1, 0), all, SetLocal(3), close]);
                if method.starts_with("read") {
                    let wrap = call(STATICALLY, BUFFER, "wrap([B)Ljava/nio/ByteBuffer;");
                    code.add(&[Local(3), self.refer(wrap)]);
                } else {
                    code.add(&[self.refer(Ref::New(STREAM.into())), Dup(1, 0), Local(3)]);
                    code.add(&[self.refer(call(SPECIAL, STREAM, "<init>([B)V"))]);
                }
                code.add(&[some, ReturnValue]).mark(0).add(&[none, ReturnValue]).end()
            }
            (READER, "release") => vec![Return],
            // What a `jrt:` URL leads to.
            ("sun/net/www/protocol/jrt/JavaRuntimeURLConnection", "findResource") => {
                const FILES: &str = "jdk/internal/loader/URLClassPath$FileLoader";
                const URL: &str = "java/net/URL";
                let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
                let (begins, slash) = (self.refer(Ref::Text("file:/jdk/modules/".into())), Ref::Text("/".into()));
                let mut code = Code::new(&[self.refer(Ref::New(FILES.into())), Dup(1, 0)]);
                code.add(&[self.refer(Ref::New(URL.into())), Dup(1, 0), begins, Local(0), concat]);
                code.add(&[self.refer(slash), concat, self.refer(call(SPECIAL, URL, &format!("<init>({TEXT})V")))]);
                code.add(&[self.refer(call(SPECIAL, FILES, "<init>(Ljava/net/URL;)V")), Local(1)]);
                let checks = if self.version.has_a_security_manager { "Z" } else { "" };
                if !checks.is_empty() {
                    code.add(&[Const(0)]);
                }
                let get = format!("getResource({TEXT}{checks})Ljdk/internal/loader/Resource;");
                code.add(&[self.refer(call(VIRTUAL, FILES, &get)), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// Whether the name in local 1 could be a file's: a system of files would overlook a slash at one of its ends, two
    /// slashes or a dot between them.
    fn is_path_in_module(&mut self) -> Vec<Ins> {
        let mut code = vec![Const(0)];
        for (does, what) in [("startsWith", "/"), ("endsWith", "/"), ("contains", "//"), ("contains", "./")] {
            let takes = if does == "contains" { "Ljava/lang/CharSequence;" } else { TEXT };
            let does = self.refer(call(VIRTUAL, "java/lang/String", &format!("{does}({takes})Z")));
            code.extend([Local(1), self.refer(Ref::Text(what.into())), does, Do(Ty::Int, Does::Or)]);
        }
        code.extend([Const(1), Do(Ty::Int, Does::Xor)]);
        code
    }

    /// Local 0 is the module's reader, and local 1 the file's name in it.
    fn path_in_module(&mut self) -> [Ins; 8] {
        let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
        let begins = self.refer(Ref::Text("/jdk/modules/".into()));
        let slash = self.refer(Ref::Text("/".into()));
        let module = self.get(READER, "module", TEXT);
        [begins, Local(0), module, concat, slash, concat, Local(1), concat]
    }
}

const READER: &str = "jdk/internal/module/SystemModuleFinders$SystemModuleReader";
const STATE: &str = "java/lang/IllegalStateException";
const ARGUMENT: &str = "java/lang/IllegalArgumentException";
