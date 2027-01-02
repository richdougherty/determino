//! A JVM as a guest: a straight interpreter of instructions made from class files. The bytes of objects, arrays and
//! static fields are in the process's memory and are read and written by request; what an object is of and how long
//! an array is never changes once it is made, and is the JVM's own.
//!
//! The JDK's classes are its real class files; its native methods are short lists of the same instructions
//! (`jvm/native/mod.rs`). The garbage collector is `jvm/collect.rs`; the heap only grows.

pub(crate) mod agents;
pub mod android;
pub(crate) mod arithmetic;
pub(crate) mod asks;
mod assertions;
mod choices;
pub mod classfile;
pub mod collect;
pub mod collectors;
pub mod compiled;
pub mod continuations;
pub(crate) mod flags;
pub mod flavour;
mod form;
pub mod heap;
pub mod image;
pub(crate) mod instructions;
pub mod intrinsics;
pub mod launcher;
pub mod layout;
mod layout_openj9;
pub mod libraries;
pub mod limits;
pub mod link;
pub mod loaders;
pub(crate) mod mains;
pub mod modules;
mod names;
pub mod native;
pub mod native_memory;
pub(crate) mod nulls;
pub(crate) mod privileges;
pub(crate) mod resolve;
pub mod safepoints;
pub(crate) mod slots;
pub(crate) mod started;
pub mod stops;
pub mod thread;
pub mod turned;
pub mod vectors;
pub mod verify;
pub mod version;

use crate::disk::system::System;
use crate::disk::Owner;
use crate::guest::Stop;
use crate::jvm::choices::Choices;
use crate::jvm::classfile::ClassFile;
use crate::jvm::collect::{Collects, GcPlan};
use crate::jvm::compiled::Compiled;
use crate::jvm::continuations::{Frozen, Walk};
use crate::jvm::flags::STRICT;
pub use crate::jvm::flavour::ClassLibrary;
use crate::jvm::flavour::Flavour;
use crate::jvm::intrinsics::{Instead, Intrinsic, Way};
use crate::jvm::layout::Width;
use crate::jvm::link::FINAL;
use crate::jvm::loaders::{is_lambda, told};
use crate::jvm::native::invoke::Unlinked;
use crate::jvm::version::Version;
use crate::memory::hotspot::FullBarriers;
use crate::memory::width::ByteOrder;
use crate::pieces::{Numbered, Numbers};
use crate::quirks::Quirk;
use crate::random::mixed;
use crate::shared::{Grown, Shared};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::sync::Arc;

pub(crate) use crate::jvm::arithmetic::*;
pub use crate::jvm::heap::*;
pub use crate::jvm::instructions::*;
pub use crate::jvm::thread::Thread;
pub(crate) use crate::jvm::thread::*;

/// How often a thread waited, and for how long while that was measured.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Waited {
    pub times: u32,
    pub nanos: i64,
    /// It waits now, and began when this was the time.
    pub since: Option<i64>,
}

/// What a JVM without it need not say of itself.
fn is_as_new<T: Default + PartialEq>(it: &T) -> bool {
    *it == T::default()
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Jvm {
    pub main: String,
    /// Of the JDK whose classes it runs.
    pub version: Version,
    pub flavour: Flavour,
    /// Whose class library it runs.
    pub class_library: ClassLibrary,
    /// Android's own class library, whose classes are in DEX files.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    library: Option<image::Image>,
    /// How many lambdas have a class.
    #[serde(default)]
    pub lambdas: u32,
    /// That library's `String` has been told that not all have Latin letters only.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub knows_of_wide_texts: bool,
    /// What that library's finalizer thread is to know.
    #[serde(default)]
    pub(crate) finalizing: crate::jvm::native::semeru::Finalizing,
    /// The faults that it has.
    pub quirks: BTreeSet<Quirk>,
    /// How the intrinsics are done, where somebody has said so. See `jvm/intrinsics/mod.rs`.
    pub(crate) ways: BTreeMap<Intrinsic, Way>,
    pub class_path: String,
    /// The processor's, by the name that Java has for it: `os.arch`.
    pub architecture: String,
    /// Its machine has IPv6.
    pub ipv6: bool,
    /// Its JDK's whole version, and who made that.
    pub build: [String; 2],
    /// What its file `release` says, by name.
    #[serde(default)]
    pub released: BTreeMap<String, String>,
    /// What C2 makes of full barriers for it.
    pub full_barriers: FullBarriers,
    /// See [`crate::memory::Memory::interpreter_fences_returns`].
    #[serde(default)]
    pub returns_behind_stores: bool,
    /// See [`crate::memory::Memory::is_all_interpreted`].
    #[serde(default)]
    pub is_all_interpreted: bool,
    pub width: Width,
    /// Whose class files it runs.
    pub system: System,
    pub java_loads: bool,
    /// What Java leaves open, and a real JVM answers in its own way or in another in each run, follows from this: the
    /// hashes of objects without one of their own, the order of Set.of's and Map.of's elements, and that of the methods
    /// of a class by reflection. The same salt gives the same answers. 0: hashes count up, methods are as in the file.
    /// To be set before the first step.
    pub salt: u64,
    /// To be set before the first step, too.
    pub collects: Collects,
    /// Of whoever drives, for the next collection.
    pub wishes: GcPlan,
    /// Of each thread: so many calls of Java methods deep, and no deeper. 0: its stack has bytes, as a real one. Before the first step, as the next.
    pub stack: u32,
    /// Of each thread's stack, in bytes, as `-Xss` has it. 0: as the JVM has it on the platform. See `jvm/limits.rs`.
    pub(crate) stack_size: u32,
    /// So many bytes of objects, and no more. 0: as many as a real JVM would take on the machine. See `jvm/limits.rs`.
    pub heap: u64,
    /// `-XX:MaxDirectMemorySize`. 0: as much as the heap can have.
    pub(crate) direct: u64,
    /// `-Xmn`: the bytes for new objects, see `Jvm::new_space`. 0: nobody said it.
    #[serde(default, skip_serializing_if = "limits::is_unset")]
    pub(crate) new_generation: u64,
    /// OpenJ9's `-Xmns` and `-Xmnx`: the same to begin with, and at most.
    #[serde(default, skip_serializing_if = "limits::are_unset")]
    pub(crate) nursery: [u64; 2],
    /// What `main` is given. Before the first step.
    pub arguments: Vec<String>,
    /// `NAME=value` each. Before the first step, too.
    pub environment: Vec<String>,
    /// On Android who has a file by its number, for who watches over that (fdsan).
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub(crate) owners_of_files: BTreeMap<i64, i64>,
    /// Where it was started.
    pub directory: String,
    /// What the options switch on and off.
    pub(crate) choices: Choices,
    /// What the system says of its user and of itself where that isn't as usual, by the names that the JDK has for it.
    pub here: BTreeMap<String, String>,
    /// How many processors `Runtime` tells of. It is only what it says: whoever drives decides how many threads go on.
    pub processors: u32,
    /// Where that one is at home.
    pub home: String,
    /// Whose its process is.
    #[serde(default, skip_serializing_if = "Owner::is_root")]
    pub user: Owner,
    /// The bytes of all objects but those that the last look for room found nobody can reach.
    pub used: u64,
    /// The most that it was, since the program last asked to begin anew.
    pub(crate) most_used: u64,
    /// See `collectors.rs`: which one was asked for, whether that of ZGC with generations, and what the collections did.
    pub(crate) chosen_collector: Option<String>,
    pub(crate) zgc_has_generations: bool,
    pub(crate) collected: collectors::Collected,
    /// How many OutOfMemoryErrors with a trace of their own are left; and after those the one for each message.
    pub(crate) errors: u8,
    pub(crate) last_errors: BTreeMap<String, i64>,
    /// The JDK's threads that look after cleared references have begun, or are about to.
    pub(crate) collector_begun: bool,
    /// The FileDescriptors that the JDK would have closed when nobody can come to them any more, and that aren't known to
    /// its cleaner yet. See `Jvm::registers_files`.
    pub(crate) unregistered_files: VecDeque<i64>,
    /// The number of the socket that `sun.nio.ch` puts in the place of one that is being closed.
    pub(crate) dead: u32,
    pub classes: Shared<Vec<Class>>,
    pub class_names: Shared<BTreeMap<Arc<str>, u32>>,
    pub methods: Grown<Method>,
    /// By `Class.name(descriptor)`.
    pub method_names: Shared<BTreeMap<Arc<str>, u32>>,
    pub selectors: Shared<BTreeMap<Arc<str>, u32>>,
    /// By the selector of a name and descriptor: those of the packages that have a package-private method of it.
    pub(crate) within: Shared<BTreeMap<u32, Vec<u32>>>,
    /// What instructions name that hasn't been found yet.
    pub refs: Shared<Vec<Ref>>,
    pub(crate) switches: Shared<Vec<Switch>>,
    pub(crate) texts: Shared<Vec<String>>,
    pub(crate) bytes: Shared<Vec<Vec<u8>>>,
    pub interned: Shared<BTreeMap<String, i64>>,
    /// Those of them that only `String.intern` has made so, and no constant of a class: such a one goes when nothing else
    /// has it, as in a real JVM, so that a program that interns other texts for as long as it runs keeps only those in use.
    #[serde(default, skip_serializing_if = "BTreeSet::is_empty")]
    pub(crate) interned_by_call: BTreeSet<i64>,
    /// The texts of Strings that native methods were given: see [`Ins::Heard`]. And the number of each.
    pub(crate) heard: Shared<Vec<String>>,
    pub(crate) heard_as: Shared<BTreeMap<String, u32>>,
    /// The program's own class loaders, in the order in which they first had to do with a class. See `jvm/loaders.rs`.
    pub loaders: Vec<i64>,
    /// By the name of a class: the loaders that must mean the same by it.
    pub(crate) agreed: BTreeMap<String, Vec<crate::jvm::loaders::Agreed>>,
    pub modules: Shared<crate::jvm::modules::Table>,
    /// Properties that the JVM has from its options.
    pub(crate) options: Vec<(String, String)>,
    /// Its options as they were given.
    pub(crate) given: Vec<String>,
    /// What else the `java` command is asked for, by its options.
    pub(crate) asks: Vec<String>,
    /// In the order in which they were given.
    pub agents: Vec<agents::Agent>,
    /// New versions of classes that a thread has read, and that aren't the case yet.
    pub(crate) changes: BTreeMap<u32, Vec<agents::Change>>,
    /// If there are agents: of each class the bytes that those are given who are asked again.
    pub(crate) originals: BTreeMap<u32, Arc<Vec<u8>>>,
    /// Android's: the DEX files that are open, and the loader of the program's class path.
    #[serde(default, skip_serializing_if = "is_as_new")]
    pub(crate) opened: Vec<android::dex_files::Opened>,
    #[serde(default, skip_serializing_if = "is_as_new")]
    pub(crate) programs_loader: i64,
    /// What was allocated, for whoever has Android's runtime count it.
    #[serde(default, skip_serializing_if = "is_as_new")]
    pub(crate) counted: native::art::debug::Counted,
    /// And its zip files.
    #[serde(default, skip_serializing_if = "is_as_new")]
    pub(crate) zips: native::zip_files::Zips,
    /// Android's regular expressions.
    #[serde(default, skip_serializing_if = "is_as_new")]
    pub(crate) patterns: native::art::regex::Patterns,
    #[serde(default, skip_serializing_if = "is_as_new")]
    pub(crate) expat: native::art::expat::Readings,
    #[serde(default, skip_serializing_if = "is_as_new")]
    pub(crate) shapes: native::art::method_handles::Shapes,
    /// What its BoringSSL has made: digests that are under way, and large numbers.
    #[serde(default, skip_serializing_if = "is_as_new")]
    pub(crate) crypto: native::art::crypto::Objects,
    /// What its ICU says of characters, once one has been asked for.
    #[serde(skip)]
    pub(crate) characters: Option<Arc<determino_base::icu::Characters>>,
    /// The same of charsets.
    #[serde(skip)]
    pub(crate) charsets: Option<Arc<determino_base::converters::Library>>,
    /// Classes that Android's runtime made for `java.lang.reflect.Proxy`.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub(crate) proxies: Vec<native::art::proxies::Proxy>,
    /// Classes of jars that an agent gave to the boot loader.
    pub(crate) for_boot: BTreeMap<String, Arc<Vec<u8>>>,
    /// The bytes of classes that are being defined, by their names.
    pub(crate) unread: BTreeMap<String, Arc<Vec<u8>>>,
    /// What agents answered about a class of the JDK's that is being loaded: None if they
    /// changed nothing.
    pub(crate) answered: BTreeMap<String, Option<crate::jvm::agents::Changed>>,
    /// Native methods of the JDK's, by class and name, that agents gave some code: it runs, and not what the JVM has for them.
    #[serde(default, skip_serializing_if = "BTreeSet::is_empty")]
    pub(crate) not_native: BTreeSet<String>,
    /// The same before that, by the array that they came in.
    pub(crate) kept_bytes: BTreeMap<i64, Vec<u8>>,
    /// Classes that these are given to define, before those above them are there, by the text of their name.
    pub(crate) read: BTreeMap<u32, Arc<ClassFile>>,
    /// Which class asked for which, by the text of its name, in vain, and why: it isn't looked for again.
    #[serde(with = "crate::memory::pairs")]
    pub(crate) unresolved: BTreeMap<(u32, Arc<str>), (i64, i64)>,
    /// The frames of continuations that have yielded, by the object that stands for them.
    pub(crate) frozen: BTreeMap<i64, Frozen>,
    /// What StackWalkers have still to tell, by the walker.
    pub(crate) walks: BTreeMap<i64, Walk>,
    /// Classes whose host wasn't there, and the class of the error by which that is known.
    pub(crate) hostless: BTreeMap<u32, String>,
    /// The protection domains that classes were defined with.
    pub(crate) domains: BTreeMap<u32, i64>,
    /// The one that all classes of the class path have, once one of them was asked for it.
    pub(crate) class_paths_domain: i64,
    /// Who signed a class: an array.
    pub(crate) signers: BTreeMap<u32, i64>,
    /// By what names it: the method that a call through a method handle or an invokedynamic goes to, and an object that
    /// it is given last (0: none).
    pub(crate) linked: BTreeMap<u32, (u32, i64)>,
    /// What couldn't be linked, and the error: from then on it is thrown at once (JVMS 5.4.3).
    pub(crate) unlinked: Vec<(Asked, Unlinked)>,
    /// What is kept of an initialization that failed: an exception to be the cause of others, or null.
    pub(crate) failures: BTreeMap<u32, i64>,
    /// Which of the program's classes have been looked at, and for those where that goes on, how far it is.
    pub(crate) checked: BTreeSet<u32>,
    pub(crate) checks: BTreeMap<u32, (crate::jvm::verify::Checked, usize)>,
    /// By class and constant: those that the JDK's code made.
    pub(crate) resolved: BTreeMap<u64, i64>,
    /// The code that was compiled, by its number as a method. See `compiler/mod.rs`.
    pub compiled: BTreeMap<u32, Compiled>,
    /// Of those, which one is run: by the method and where it begins, 0 or a loop's first instruction.
    #[serde(with = "crate::memory::pairs")]
    pub(crate) versions: BTreeMap<(u32, u32), u32>,
    /// The threads by their Thread objects, once they were started.
    pub(crate) threads: started::Started,
    /// The method for a monitor that another thread has.
    pub(crate) blocked: u32,
    /// Those whom the JVM doesn't wait for at its end.
    pub daemons: BTreeSet<u32>,
    /// Directories that are being read: the names that are left, the next one last.
    pub(crate) listings: BTreeMap<i64, Vec<Listed>>,
    /// How many there have been: the number of the last.
    pub(crate) listed: i64,
    /// What zlib keeps, by the number that a Deflater or Inflater has for it.
    pub(crate) streams: BTreeMap<i64, crate::jvm::native::zip::Stream>,
    /// Those of Android's ICU.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub(crate) converters: BTreeMap<i64, determino_base::converters::Converter>,
    /// Where an exception was made: methods and places in them, the innermost first.
    pub(crate) traces: BTreeMap<i64, Vec<(u32, u32)>>,
    /// What is told of threads and hasn't been read yet, by the object that it is asked with: see `os/thread_info.rs`.
    pub(crate) reports: BTreeMap<i64, VecDeque<i64>>,
    /// By Thread object: how it was blocked at a monitor, and how it waited, parked or slept.
    pub waits: BTreeMap<i64, [Waited; 2]>,
    /// The program wants to know how long, too.
    pub times_waits: bool,
    /// What a Semeru's thread counts as in the processor time of `JvmCpuMonitorMXBean`, by its number: only those that a
    /// program has said something of.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub categories: BTreeMap<i64, i64>,
    /// What the program has set options of the JVM to: a number, the bits of one, or an interned String.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub(crate) settings: BTreeMap<u32, i64>,
    /// The most threads that there were at one time, since that was last forgotten.
    pub peak: u32,
    /// The exceptions that were made in a method that their traces leave out.
    pub(crate) hidden_tops: BTreeSet<i64>,
    /// The classes that a collection has let go of, with their loaders. Nobody can come by them.
    pub unloaded: BTreeSet<u32>,
    /// By their numbers, which count up as objects are made, until a collection packs them.
    pub(crate) objects: Numbered<Object>,
    /// Which objects have which numbers.
    #[serde(default, skip_serializing_if = "Numbering::is_plain")]
    pub numbering: Numbering,
    /// Of each class: how many objects were made, and how many bytes all their words are. What was collected counts too.
    pub(crate) made_of: Shared<Vec<(u64, u64)>>,
    /// Of the memory outside the heap.
    #[serde(default)]
    pub native: native_memory::NativeMemory,
    /// The widest vectors in bytes, by an option: 0 is the processor's usual.
    #[serde(default)]
    pub(crate) vectors: u32,
    /// Those that a script plays.
    #[serde(default, skip_serializing_if = "libraries::Libraries::is_empty")]
    pub libraries: libraries::Libraries,
    /// For each eight bytes of memory, the object they are in, and one more than its number: 0 is none.
    pub owners: Numbers,
    /// Where new ones go.
    pub addresses: heap::Addresses,
    /// Those that a debugger wants kept, and how often it said so.
    pub kept_for_debugger: BTreeMap<i64, u32>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Class {
    pub name: Arc<str>,
    pub flags: u16,
    pub above: Option<u32>,
    pub interfaces: Vec<u32>,
    /// Itself and all above it, interfaces too, in order.
    pub all: Vec<u32>,
    /// The fields of an object, those of the classes above first.
    pub fields: Arc<Vec<Field>>,
    /// Its objects have a `finalize` that does something.
    pub finalizes: bool,
    pub statics: Arc<Vec<Field>>,
    /// Of an object, with its header.
    pub size: u32,
    /// Fields of it or of a class above are kept off the cache lines of others.
    pub apart: bool,
    /// Of OpenJ9: where 4 bytes at its end are free for a class below, or 0.
    pub free: u32,
    /// Of OpenJ9: its objects have a word for their monitor, and one for the collector's list of those with a `finalize`.
    pub has_lock_word: bool,
    pub has_finalizer_link: bool,
    /// Where the JVM's own fields are, of it and of those above, and how long each is.
    pub hidden: Vec<(u32, u32)>,
    /// The object that holds the statics. Its address is what a thread locks to initialize the class.
    pub statics_at: u64,
    /// By selector, in order: its own and those above.
    pub virtuals: Vec<(u32, u32)>,
    pub file: Option<Arc<ClassFile>>,
    pub init: Init,
    /// Its Class object, once somebody asked for it.
    pub mirror: i64,
    /// Of an array's class: its elements' descriptor.
    pub element: Option<Arc<str>>,
    /// What each of them is.
    pub each: Element,
    /// It is what an agent left of a version of this class: only methods that are under way are of it.
    pub now: Option<u32>,
}

impl Class {
    /// What [`Ins::IsArray`], [`Ins::IsInterface`] and [`Ins::IsPrimitive`] ask.
    pub(crate) fn is(&self, what: Ins) -> bool {
        match what {
            Ins::IsArray => self.element.is_some(),
            Ins::IsInterface => self.flags & 0x200 != 0,
            _ => self.above.is_none() && self.file.is_none(),
        }
    }

    /// Its name is found by nobody, and has a `/` where it is shown.
    pub fn is_hidden(&self) -> bool {
        self.file.as_ref().map_or(is_lambda(&self.name) && !self.name.starts_with('['), |f| f.hidden)
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Init {
    No,
    By(u32),
    Done,
    /// Its initializer threw something.
    Failed,
}

/// What a thread that needs a class initialized does next, having the class's lock.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Must {
    /// It is initialized, or this thread is at it further out.
    Nothing,
    Initialize,
    Wait,
    Fail,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Field {
    pub name: String,
    pub descriptor: String,
    pub flags: u16,
    /// How far from where its object begins, or the object with the statics.
    pub at: u32,
    /// A store of null throws: the JDK's `@NullRestricted` says so, with previews on 28, and its class was a value class
    /// when this one was defined.
    #[serde(default)]
    pub never_null: bool,
}

impl Field {
    /// One that a class file has, at this place.
    fn at(f: &classfile::Member, at: u32) -> Field {
        Field { name: f.name.clone(), descriptor: f.descriptor.clone(), flags: f.flags, at, never_null: false }
    }

    /// One that the JVM has for itself, and no class file.
    pub(crate) fn of_the_jvm(name: &str, descriptor: &str, at: u32) -> Field {
        Field { name: name.into(), descriptor: descriptor.into(), flags: 0, at, never_null: false }
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Method {
    /// `Class.name(descriptor)`.
    pub name: Arc<str>,
    pub class: u32,
    pub flags: u16,
    /// Which of its class file's methods it is; none: made by the JVM.
    pub member: Option<u32>,
    /// In slots.
    pub arguments: u32,
    pub locals: u32,
    /// A native method that HotSpot calls through a wrapper: on the way back that has a full fence.
    pub fences: bool,
    /// Empty until it is first called.
    pub code: Vec<Ins>,
    /// Where each instruction is in the class file's bytes.
    pub bytecode: Vec<u16>,
    pub handlers: Vec<Handler>,
    /// What the JVM has in its place: it runs, unless whoever drives wants the Java code.
    pub instead: Option<Instead>,
    /// It is such code, of this one.
    pub own: Option<Intrinsic>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Handler {
    pub from: u32,
    pub to: u32,
    pub at: u32,
    /// None: whatever is thrown.
    pub class: Option<Arc<str>>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Switch {
    pub other: u32,
    /// In the order of the keys.
    pub cases: Vec<(i32, u32)>,
}

/// The first thread's first method.
pub(crate) const STARTS: &str = "the JVM's call of main";

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Ref {
    /// The name of the main class as a String, and its main method: looked up when a thread comes there, so a JVM can
    /// be given its main class until then.
    Main,
    MainMethod,
    /// What `sun.java.command` says, as a String.
    Command,
    /// Who is given the Thread and what nothing took in it: this method, or the launcher's own words if there is no main class.
    UncaughtOfMain {
        usual: u32,
    },
    /// The array of its arguments, over a 0.
    Arguments,
    /// By the bytecode that names it: getstatic, putstatic, getfield, putfield.
    Field {
        op: u8,
        class: String,
        name: String,
        descriptor: String,
    },
    /// invokevirtual, invokespecial, invokestatic, invokeinterface.
    Method {
        op: u8,
        class: String,
        name: String,
        /// Whether the class file names it as an interface's; none if the JVM itself calls.
        as_interfaces: Option<bool>,
    },
    New(String),
    NewArray(String),
    /// An array of arrays, so many levels of it made at once.
    NewArrays(String, u8),
    Cast(String),
    InstanceOf(String),
    Text(String),
    Mirror(String),
    /// The same, as a constant of this class names it: if it isn't there, that is kept for that class.
    Named {
        by: u32,
        class: String,
    },
    /// A lambda or a method reference: the method made for it calls `call`.
    Lambda {
        interface: String,
        method: String,
        checked: String,
        captured: Vec<String>,
        kind: u8,
        /// Whether the class file names the method as an interface's.
        as_interfaces: bool,
        class: String,
        target: String,
        /// Its class and constant.
        site: (u32, u16),
    },
    /// A `switch` over types: what it is on, each label, and its class and constant.
    Switch {
        on: String,
        labels: Vec<Ref>,
        site: (u32, u16),
    },
    /// A constant of a class that the JDK's code has to make: a method handle, a method's type, or a dynamic one.
    Constant {
        class: u32,
        index: u16,
    },
    /// An invokedynamic, by its class and constant.
    Site {
        class: u32,
        index: u16,
    },
}

impl Jvm {
    /// Its files are those of this computer.
    pub(crate) fn uses_host(&self) -> bool {
        !self.here.is_empty()
    }

    /// Whether it is the call of `main` that a JVM makes when it has started.
    pub fn is_what_starts(&self, method: u32) -> bool {
        *self.methods[method as usize].name == *STARTS
    }

    /// Whether its interpreter, on a processor where that matters, has a barrier of stores before this `return`: HotSpot's
    /// and Android's before each, OpenJ9's before a constructor's. One that stands there for a final field is that one.
    pub(crate) fn ends_behind_stores(&self, method: u32, at: u32) -> bool {
        let m = &self.methods[method as usize];
        let before = at.checked_sub(1).map(|n| m.code[n as usize]);
        let is_not_openj9 = match self.flavour {
            Flavour::HotSpot | Flavour::Art => true,
            Flavour::OpenJ9 => false,
        };
        is_not_openj9
            || m.name.contains(".<init>(")
                && !matches!(before, Some(Ins::StoreFence(crate::memory::hotspot::Stays::Final)))
    }

    /// The thread is at the end of a constructor: of which object, and which of its final fields are frozen there (JLS 17.5), those
    /// of the constructor's class. Strict ones are where the constructor above is about to be called. Nothing in compiled code,
    /// which doesn't say which constructor it is that ends.
    pub fn freezes(&self, t: &thread::Thread) -> Option<(i64, Vec<(u64, u8)>)> {
        let f = t.frames.last().filter(|f| !self.compiled.contains_key(&f.method))?;
        let m = &self.methods[f.method as usize];
        let class = &self.classes[m.class as usize];
        let above = class.above.map_or(0, |c| self.classes[c as usize].fields.len());
        let flags = if m.code.get(f.at as usize + 1) == Some(&Ins::Return) { FINAL } else { FINAL | STRICT };
        let object = t.slots[f.base as usize];
        let fields = class.fields[above..].iter().filter(|f| f.flags & flags == flags);
        Some((object, fields.map(|f| (object as u64 + f.at as u64, Element::of(&f.descriptor).size())).collect()))
    }

    /// Will run the main class.
    pub fn new(main: &str, version: Version) -> Jvm {
        Jvm::with_path(main, "/app", version)
    }

    /// The main class, or a jar whose manifest names it. The JVM itself finds the classes of a program that is all in
    /// `/app`, in one step for each file. Any other path is for the JDK's own loader, as in a real JVM.
    pub fn with_path(main: &str, class_path: &str, version: Version) -> Jvm {
        Jvm::of(Flavour::default(), ClassLibrary::default(), main, class_path, version)
    }

    fn of(flavour: Flavour, class_library: ClassLibrary, main: &str, class_path: &str, version: Version) -> Jvm {
        let mut j = Jvm {
            main: main.into(),
            version,
            flavour,
            class_library,
            library: None,
            lambdas: 0,
            knows_of_wide_texts: false,
            finalizing: Default::default(),
            quirks: BTreeSet::new(),
            ways: BTreeMap::new(),
            java_loads: class_path != "/app",
            class_path: class_path.into(),
            architecture: "amd64".into(),
            ipv6: false,
            build: Default::default(),
            released: Default::default(),
            full_barriers: FullBarriers::default(),
            returns_behind_stores: false,
            is_all_interpreted: false,
            width: Width::default(),
            system: System::Linux,
            salt: 0,
            collects: Collects::Asked,
            wishes: GcPlan::default(),
            stack: 0,
            stack_size: 0,
            heap: 0,
            direct: 0,
            new_generation: 0,
            nursery: [0; 2],
            arguments: Vec::new(),
            environment: Vec::new(),
            owners_of_files: BTreeMap::new(),
            directory: "/".into(),
            here: BTreeMap::new(),
            processors: 4,
            user: Owner::ROOT,
            home: "/".into(),
            used: 0,
            most_used: 0,
            chosen_collector: None,
            zgc_has_generations: false,
            collected: Default::default(),
            errors: crate::jvm::limits::ERRORS,
            last_errors: BTreeMap::new(),
            collector_begun: false,
            unregistered_files: VecDeque::new(),
            dead: u32::MAX,
            classes: Shared::default(),
            class_names: Shared::default(),
            methods: Grown::default(),
            method_names: Shared::default(),
            selectors: Shared::default(),
            within: Shared::default(),
            refs: Shared::default(),
            switches: Shared::default(),
            texts: Shared::default(),
            bytes: Shared::default(),
            interned: Shared::default(),
            interned_by_call: BTreeSet::new(),
            heard: Shared::default(),
            heard_as: Shared::default(),
            loaders: Vec::new(),
            agreed: BTreeMap::new(),
            modules: Default::default(),
            options: Vec::new(),
            given: Vec::new(),
            asks: Vec::new(),
            agents: Vec::new(),
            changes: BTreeMap::new(),
            originals: BTreeMap::new(),
            opened: vec![],
            zips: Default::default(),
            proxies: vec![],
            characters: None,
            charsets: None,
            patterns: Default::default(),
            expat: Default::default(),
            shapes: vec![],
            crypto: Default::default(),
            programs_loader: 0,
            counted: Default::default(),
            for_boot: BTreeMap::new(),
            unread: BTreeMap::new(),
            answered: BTreeMap::new(),
            not_native: BTreeSet::new(),
            kept_bytes: BTreeMap::new(),
            read: BTreeMap::new(),
            unresolved: BTreeMap::new(),
            frozen: BTreeMap::new(),
            walks: BTreeMap::new(),
            hostless: BTreeMap::new(),
            domains: BTreeMap::new(),
            choices: Choices::of(flavour, version),
            class_paths_domain: 0,
            signers: BTreeMap::new(),
            linked: BTreeMap::new(),
            unlinked: vec![],
            compiled: BTreeMap::new(),
            versions: BTreeMap::new(),
            failures: BTreeMap::new(),
            checked: BTreeSet::new(),
            checks: BTreeMap::new(),
            resolved: BTreeMap::new(),
            threads: Default::default(),
            blocked: 0,
            daemons: BTreeSet::new(),
            listings: BTreeMap::new(),
            listed: 0,
            streams: BTreeMap::new(),
            converters: BTreeMap::new(),
            traces: BTreeMap::new(),
            reports: BTreeMap::new(),
            waits: BTreeMap::new(),
            times_waits: false,
            categories: BTreeMap::new(),
            settings: BTreeMap::new(),
            peak: 0,
            hidden_tops: BTreeSet::new(),
            unloaded: BTreeSet::new(),
            objects: Numbered::default(),
            numbering: Numbering::default(),
            made_of: Shared::default(),
            native: Default::default(),
            vectors: 0,
            libraries: Default::default(),
            owners: Default::default(),
            addresses: Default::default(),
            kept_for_debugger: BTreeMap::new(),
        };
        // Address 0 is null.
        j.owners.extend(2, 0);
        j.begin();
        j
    }

    /// Which byte of a number is first in memory.
    #[inline]
    pub fn byte_order(&self) -> ByteOrder {
        ByteOrder::of(&self.architecture)
    }

    /// Before it begins: it runs on the same processor and system as another, with the same faults, and nothing else is
    /// the same.
    pub fn on_the_machine_of(&mut self, other: &Jvm) {
        self.is_an(other.flavour, other.class_library);
        self.quirks = other.quirks.clone();
        self.native.checks = other.native.checks;
        self.ways = other.ways.clone();
        self.system = other.system;
        self.directory = other.directory.clone();
        (self.user, self.home) = (other.user, other.home.clone());
        (self.collects, self.processors) = (other.collects, other.processors);
        if other.width == Width::Bits32 {
            self.has_32_bits();
        }
        self.width = other.width;
        self.architecture = other.architecture.clone();
        self.ipv6 = other.ipv6;
        self.build = other.build.clone();
        self.released = other.released.clone();
        self.full_barriers = other.full_barriers;
        self.returns_behind_stores = other.returns_behind_stores;
        self.is_all_interpreted = other.is_all_interpreted;
    }

    /// It is this one from its beginning. Before anything else is said of it but its main class, its path and its JDK.
    fn is_an(&mut self, flavour: Flavour, library: ClassLibrary) {
        if (self.flavour, self.class_library) != (flavour, library) {
            *self = Jvm::of(flavour, library, &self.main, &self.class_path, self.version);
        }
    }

    /// The same on the machine that it has been given.
    pub fn becomes(&mut self, flavour: Flavour) {
        let was = self.clone();
        self.is_an(flavour, was.class_library);
        self.on_the_machine_of(&Jvm { flavour, ..was });
    }

    pub fn has_androids_library(&self) -> bool {
        match self.class_library {
            ClassLibrary::Android => true,
            ClassLibrary::OpenJdk | ClassLibrary::Semeru => false,
        }
    }

    /// Whether its class library is OpenJ9's own, where the question has the same answer for OpenJDK's and Android's.
    pub fn has_semerus_library(&self) -> bool {
        match self.class_library {
            ClassLibrary::Semeru => true,
            ClassLibrary::OpenJdk | ClassLibrary::Android => false,
        }
    }

    /// Before it begins: its JDK has OpenJ9's own class library.
    pub fn runs_semerus_library(&mut self) {
        self.class_library = ClassLibrary::Semeru;
    }

    /// Before it begins: it is Android's runtime, and this its class library. Its programs are DEX files as well.
    pub fn runs_android(&mut self, library: image::Image) {
        self.becomes(Flavour::Art);
        self.class_library = ClassLibrary::Android;
        self.library = Some(library);
        self.has_environment(&self.environment.clone());
        // The runtime knows its way in the loader of the class path, and doesn't call it.
        self.java_loads = false;
        self.choices.reads_dex = true;
    }

    /// See the fields `stack` and `heap`.
    pub fn has_limits(&mut self, stack: u32, heap: u64) {
        (self.stack, self.heap) = (stack, heap);
        // A full heap has it collected, and what comes of that needs the JDK's threads for it.
        if (heap > 0 || self.new_space() > 0) && self.collects == Collects::Asked {
            self.collects = Collects::Always;
        }
    }

    /// A path of the disk's as the program is told of it. One that begins nowhere stays so.
    pub(crate) fn absolute(&self, path: &str) -> String {
        match self.system.is_windows() {
            true if path.starts_with('/') => crate::disk::windows::to_windows_path(path),
            true => path.replace('/', "\\"),
            false => path.into(),
        }
    }

    /// On Windows: a path of the program's, from the directory in which it runs.
    pub(crate) fn whole_path(&self, path: &str) -> String {
        if self.directory == "/" {
            path.into()
        } else {
            crate::disk::windows::from(&self.directory, path)
        }
    }

    /// The words of the command that would start it.
    pub fn command_line(&self) -> Vec<String> {
        let is_windows = self.system.is_windows();
        let there = |p: &str| self.absolute(p);
        let mut all = vec![there(if is_windows { "/jdk/bin/java.exe" } else { "/jdk/bin/java" })];
        all.extend(self.given.iter().cloned());
        if self.has_main_module() {
            all.extend(["-m".into(), self.main.clone()]);
        } else if self.main.ends_with(".jar") {
            all.extend(["-jar".into(), there(&self.main)]);
        } else {
            let separator = if is_windows { ";" } else { ":" };
            let path: Vec<_> = self.class_path.split(':').map(there).collect();
            all.extend(["-cp".into(), path.join(separator), self.main.replace('/', ".")]);
        }
        all.extend(self.arguments.iter().cloned());
        all
    }

    /// The program and its arguments, as `sun.java.command` has them and another JVM's list of JVMs shows them.
    pub fn program_line(&self) -> String {
        let is_a_path = self.main.ends_with(".jar") || self.has_main_module();
        let main = if is_a_path { self.main.clone() } else { self.main.replace('/', ".") };
        [&[main][..], &self.arguments].concat().join(" ")
    }

    /// Another main class, while the thread that runs it hasn't come to it. Gives the one it had. None if either is a jar,
    /// or a module's: that is part of the path, too, so it can't be another for the same start.
    pub fn replace_main(&mut self, main: &str) -> Option<String> {
        let jar = |m: &str| m.ends_with(".jar");
        (!jar(main) && !jar(&self.main) && !self.has_main_module())
            .then(|| std::mem::replace(&mut self.main, main.into()))
    }

    /// Whether the thread is one of a `java.lang.ref.Cleaner` and waits for the next object to clean up after.
    pub fn is_idle_cleaner(&self, thread: &Thread) -> bool {
        let mut names = thread.frames.iter().map(|f| &*self.methods[f.method as usize].name);
        names.any(|name| name == "jdk/internal/ref/CleanerImpl.run()V")
            && names.next().is_some_and(|name| name.starts_with("java/lang/ref/ReferenceQueue.remove("))
    }

    pub fn is_daemon(&self, t: u32) -> bool {
        self.daemons.contains(&t)
    }

    pub(crate) fn mixed(&self, n: u64) -> u64 {
        mixed(self.salt, n)
    }

    /// Where an exception was made, a line a frame.
    pub fn trace(&self, exception: i64) -> String {
        let mut out = String::new();
        for (m, at) in self.traces.get(&exception).into_iter().flatten() {
            let m = &self.methods[*m as usize];
            let line = self.line(m, *at as usize).map_or(String::new(), |l| format!(" line {l}"));
            out += &format!("    at {}{line}\n", m.name);
        }
        out
    }

    /// Each class that was loaded, and how many objects there are of each.
    pub fn class_summary(&self) -> String {
        let mut counts = vec![0u32; self.classes.len()];
        self.objects.iter().filter(|o| o.kind != Kind::Statics).for_each(|o| counts[o.class as usize] += 1);
        let mut out = String::new();
        for (c, n) in self.classes.iter().zip(counts) {
            let init = match c.init {
                Init::No => "not initialized",
                Init::By(t) => &format!("being initialized by thread {t}"),
                Init::Done => "initialized",
                Init::Failed => "failed to be initialized",
            };
            out += &format!("{}: {init}, {n} objects\n", told(&c.name));
        }
        out + &self.modules.shown()
    }

    /// What the class file says of a method: none if the JVM made it.
    pub fn member_of(&self, m: &Method) -> Option<&crate::jvm::classfile::Member> {
        self.classes[m.class as usize].file.as_ref()?.methods.get(m.member? as usize)
    }

    /// How many bytes its code has in the class file.
    pub fn code_size(&self, m: &Method) -> usize {
        self.member_of(m).and_then(|m| m.code.as_ref()).map_or(0, |c| c.bytes.len())
    }

    pub fn is_a(&self, class: u32, above: u32) -> bool {
        let (c, a) = (&self.classes[class as usize], &self.classes[above as usize]);
        if c.all.binary_search(&above).is_ok() {
            return true;
        }
        // An array of a class is one of the classes above it, too.
        match (&c.element, &a.element) {
            (Some(x), Some(y)) if x.len() > 1 && y.len() > 1 => {
                let find =
                    |d: &str| self.class_names.get(d.strip_prefix('L').map_or(d, |d| &d[..d.len() - 1])).copied();
                find(x).zip(find(y)).is_some_and(|(x, y)| self.is_a(x, y))
            }
            _ => false,
        }
    }

    pub(crate) fn virtual_method(&self, reference: i64, selector: u32) -> Result<u32, Trouble> {
        let c = self.class_of(reference)?;
        match c.virtuals.binary_search_by_key(&selector, |v| v.0) {
            Ok(i) => Ok(c.virtuals[i].1),
            Err(_) => {
                let name = self.selectors.iter().find(|s| *s.1 == selector).map_or("?", |s| s.0);
                Err(Stop(format!("{}.{name}, which no class has", c.name)).into())
            }
        }
    }
}
