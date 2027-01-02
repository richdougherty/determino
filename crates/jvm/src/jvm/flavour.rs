//! Which JVM runs the JDK's classes: HotSpot, or OpenJ9 as in IBM Semeru. What an OpenJ9 does of its own is all here, or in the
//! function of [`Flavour`] that the code asks by name.
//!
//! The JDK's classes are HotSpot's for both, with OpenJ9's rules under them. OpenJ9 has some classes of its own in their
//! place; what a program sees of those is made here where it is known, and else is among the limits.
//!
//! The texts were seen on Semeru 21.0.13 and 25.0.5 with OpenJ9 0.63.

use crate::jvm::loaders::{is_name, plain, shown};
use crate::jvm::Trouble;
use crate::memory::hotspot::Maker;
use crate::memory::width::ByteOrder;
use crate::quirks::Quirk;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Whose class library a JVM runs. OpenJ9 runs OpenJDK's too, HotSpot only that, and Android's runtime only Android's.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum ClassLibrary {
    /// OpenJDK's, as the JDKs with HotSpot have it.
    #[default]
    OpenJdk,
    /// OpenJ9's own, as IBM's Semeru has it, which no other JVM can run. See `native/semeru.rs`.
    Semeru,
    /// Android's, whose classes are in DEX files.
    Android,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Flavour {
    #[default]
    HotSpot,
    OpenJ9,
    /// Android's runtime, with Android's own class library. What it does isn't yet held against a real one where the code says
    /// `HotSpot | Art`.
    Art,
}

use Flavour::*;

pub(crate) const INDEX: &str = "java/lang/ArrayIndexOutOfBoundsException";
const STORE: &str = "java/lang/ArrayStoreException";
/// Where its JVM has its own libraries.
pub(crate) const OF_OPENJ9: &str = "/jdk/lib/default:/jdk/lib";

/// What the two do in ways of their own, where a yes or no says it: each question has both answers here. Texts, and what takes
/// more than a line, are functions of [`Flavour`] or stand where they are needed.
pub struct Rules {
    /// A monitor that a thread waits for is told among those it has, if it took it more than once.
    pub tells_what_it_waits_for_again: bool,
    /// The monitor of a synchronized method that a thread waits to enter is told among those it has.
    pub tells_what_it_enters: bool,
    /// Who waits for a thread of a deadlock is always among the deadlocked: in HotSpot it hangs on the order.
    pub tells_who_waits_for_a_circle: bool,
    /// What an initializer threw is kept as it is, for who comes to the class later. HotSpot keeps a new object that tells
    /// of it.
    pub(crate) keeps_what_an_initializer_threw: bool,
    /// In the words on what was null, `String` and `Object` stand without their package.
    pub(crate) shortens_names: bool,
    /// An identity hash can be negative.
    pub(crate) hashes_can_be_below_zero: bool,
    /// Reflection gives methods and constructors as the class file has them. HotSpot's order comes from where their names are
    /// in memory.
    pub(crate) gives_methods_in_order: bool,
    /// Who lets a monitor go chooses whom it will wake before that, and wakes it after; by then that one may wait on something
    /// else, and wakes from that.
    pub(crate) can_wake_too_late: bool,
    /// Its compiler has a method as a list of statements, and not as a graph in which loads and stores float: stores stay in
    /// their order, and a load is made where its value is first asked for, if nothing holds it before that.
    pub(crate) compiles_statements: bool,
    /// A quick compiler runs first, that differs from the other in what others can see.
    pub has_a_quick_compiler: bool,
    /// A monitor that a call entered and didn't leave is let go of when the call ends.
    pub(crate) lets_go_of_what_a_call_left_locked: bool,
    /// The way into a native method and back has a fence.
    pub(crate) fences_calls_of_native_methods: bool,
    /// A method handle that is null is found before the JDK's code for the call runs.
    pub(crate) looks_at_a_handle_first: bool,
    /// Of interfaces that declare methods with a body, those above come before those below.
    pub(crate) has_bodies_above_first: bool,
    /// The frames that a trace leaves out are among those that a frozen thread tells of.
    pub(crate) counts_hidden_frames: bool,
    /// An agent that asks for the classes of a loader is told of `int[]` and the like too.
    pub(crate) knows_arrays_of_numbers_by_loader: bool,
    /// `@ReservedStackAccess` is heeded.
    pub(crate) heeds_reserved_stack: bool,
    /// An exception holds the classes of the methods in its trace. Otherwise there are only numbers in it.
    pub(crate) traces_hold_classes: bool,
}

const HOTSPOT: Rules = Rules {
    tells_what_it_waits_for_again: true,
    tells_what_it_enters: false,
    tells_who_waits_for_a_circle: false,
    keeps_what_an_initializer_threw: false,
    shortens_names: true,
    hashes_can_be_below_zero: false,
    gives_methods_in_order: false,
    can_wake_too_late: true,
    compiles_statements: false,
    has_a_quick_compiler: true,
    lets_go_of_what_a_call_left_locked: true,
    fences_calls_of_native_methods: true,
    looks_at_a_handle_first: true,
    has_bodies_above_first: true,
    counts_hidden_frames: true,
    knows_arrays_of_numbers_by_loader: false,
    heeds_reserved_stack: true,
    traces_hold_classes: true,
};

const OPENJ9: Rules = Rules {
    tells_what_it_waits_for_again: false,
    tells_what_it_enters: true,
    tells_who_waits_for_a_circle: true,
    keeps_what_an_initializer_threw: true,
    shortens_names: false,
    hashes_can_be_below_zero: true,
    gives_methods_in_order: true,
    can_wake_too_late: false,
    compiles_statements: true,
    has_a_quick_compiler: false,
    lets_go_of_what_a_call_left_locked: false,
    fences_calls_of_native_methods: false,
    looks_at_a_handle_first: false,
    has_bodies_above_first: false,
    counts_hidden_frames: false,
    knows_arrays_of_numbers_by_loader: true,
    heeds_reserved_stack: false,
    traces_hold_classes: false,
};

/// Each answer is ART's own. Where Android has nothing that could ask, the answer is HotSpot's and the line says so.
const ART: Rules = Rules {
    // Nothing on Android asks these three: it has no `java.lang.management`.
    tells_what_it_waits_for_again: true,
    tells_what_it_enters: false,
    tells_who_waits_for_a_circle: false,
    keeps_what_an_initializer_threw: true,
    // Not asked: the words on what was null are ART's own.
    shortens_names: true,
    // 28 bits of the lock word.
    hashes_can_be_below_zero: false,
    // Not asked: its reflection has an order of its own.
    gives_methods_in_order: false,
    can_wake_too_late: false,
    // Not asked: its compiler is apart.
    compiles_statements: false,
    has_a_quick_compiler: false,
    // Not settled: ART lets go of such a monitor and throws IllegalMonitorStateException. No compiler makes such code.
    lets_go_of_what_a_call_left_locked: true,
    // Not settled: a native method without `@FastNative` changes the thread's state on its way in and out.
    fences_calls_of_native_methods: true,
    looks_at_a_handle_first: false,
    // `InitializeDefaultInterfaceRecursive` goes to the interfaces above first.
    has_bodies_above_first: true,
    // Not asked: it has no continuations.
    counts_hidden_frames: true,
    // Not asked: it takes no agents.
    knows_arrays_of_numbers_by_loader: false,
    // ART knows no such annotation, though the library's code has it.
    heeds_reserved_stack: false,
    // Its trace is an array with the methods' classes after the first element.
    traces_hold_classes: true,
};

impl std::ops::Deref for Flavour {
    type Target = Rules;

    fn deref(&self) -> &Rules {
        match self {
            HotSpot => &HOTSPOT,
            Art => &ART,
            OpenJ9 => &OPENJ9,
        }
    }
}

impl Flavour {
    pub fn named(name: &str) -> Result<Flavour, String> {
        match name {
            "hotspot" => Ok(HotSpot),
            "openj9" => Ok(OpenJ9),
            "art" => Ok(Art),
            _ => Err(format!("there is no JVM {name}, but hotspot, openj9 and art")),
        }
    }

    /// Whose instructions the memory has for it.
    pub fn maker(self) -> Maker {
        match self {
            HotSpot => Maker::HotSpot,
            Art => Maker::Art,
            OpenJ9 => Maker::OpenJ9,
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            HotSpot => "hotspot",
            Art => "art",
            OpenJ9 => "openj9",
        }
    }

    /// Whether this JVM can have it. Those of a system are none of its own.
    pub fn can_have(self, quirk: Quirk) -> bool {
        let is_openj9 = match self {
            OpenJ9 => true,
            // No quirk is Android's so far.
            HotSpot | Art => false,
        };
        quirk.is_openj9s() == is_openj9
    }

    fn or(self, hotspot: &str, openj9: Option<&str>) -> Option<String> {
        match self {
            HotSpot | Art => Some(hotspot.into()),
            OpenJ9 => openj9.map(Into::into),
        }
    }

    pub(crate) fn by_zero(self) -> Trouble {
        let text = match self {
            HotSpot => "/ by zero",
            OpenJ9 | Art => "divide by zero",
        };
        Trouble::Throw("java/lang/ArithmeticException", Some(text.into()))
    }

    pub(crate) fn no_index(self, i: i64, length: u32) -> Trouble {
        let text = match self {
            HotSpot => format!("Index {i} out of bounds for length {length}"),
            Art => format!("length={length}; index={i}"),
            OpenJ9 => format!("Array index out of range: {i}"),
        };
        Trouble::Throw(INDEX, Some(text))
    }

    /// An array doesn't take this. The text is HotSpot's.
    pub(crate) fn no_store(self, text: String) -> Trouble {
        Trouble::Throw(STORE, self.or(&text, None))
    }

    /// An arraycopy goes past an end of an array of this length, from this index on. The text is HotSpot's.
    pub(crate) fn no_copy(self, text: String, at: i64, length: i64) -> Trouble {
        // OpenJ9 names the first index that isn't there.
        let first = if at < 0 { at } else { at.max(length) };
        Trouble::Throw(INDEX, self.or(&text, Some(&format!("Array index out of range: {first}"))))
    }

    /// `before`: the name of the method that needs the monitor.
    pub(crate) fn not_owner(self, before: &str) -> Option<String> {
        if self == Art {
            return Some(format!("object not locked by thread before {before}()"));
        }
        self.or("current thread is not owner", None)
    }

    pub(crate) fn sleep_interrupted(self) -> Option<&'static str> {
        match self {
            HotSpot => Some("sleep interrupted"),
            OpenJ9 | Art => None,
        }
    }

    pub(crate) fn not_cloneable(self, class: String) -> Option<String> {
        if self == Art {
            return Some(format!("Class {class} doesn't implement Cloneable"));
        }
        self.or(&class, None)
    }

    /// The whole of what it says of a cast, by the names of the two classes; none: HotSpot's, that goes on with modules and loaders.
    pub(crate) fn no_cast(self, from: &str, to: &str) -> Option<String> {
        // ART shows an array as the language writes it.
        let shown = |name: &str| match name.starts_with('[') {
            true => crate::jvm::native::invoke::type_shown(&name.replace('.', "/")),
            false => name.to_string(),
        };
        match self {
            HotSpot => None,
            OpenJ9 => Some(format!("{from} incompatible with {to}")),
            Art => Some(format!("{} cannot be cast to {}", shown(from), shown(to))),
        }
    }

    /// `external`: as HotSpot shows it, `int A.b(long)`; `short`: `b(J)I`.
    pub(crate) fn no_native(self, external: &str, class: &str, short: &str) -> String {
        match self {
            HotSpot => format!("'{external}'"),
            Art => {
                // The names under which a library would have it, without and with the types that it takes.
                let mangled = |text: &str| {
                    let one = |c: char| match c {
                        '/' | '.' => "_".into(),
                        '_' => "_1".into(),
                        ';' => "_2".into(),
                        '[' => "_3".into(),
                        c if c.is_ascii_alphanumeric() => c.to_string(),
                        c => c.encode_utf16(&mut [0; 2]).iter().map(|u| format!("_0{u:04x}")).collect(),
                    };
                    text.chars().map(one).collect::<String>()
                };
                let (name, takes) = short.split_once('(').unwrap_or((short, ")"));
                let plain = format!("Java_{}_{}", mangled(class), mangled(name));
                let takes = mangled(takes.split(')').next().unwrap_or(""));
                format!("No implementation found for {external} (tried {plain} and {plain}__{takes}) - is the library loaded, e.g. System.loadLibrary?")
            }
            OpenJ9 => format!("{class}.{short}"),
        }
    }

    pub(crate) fn no_field(self, class: &str, of_type: &str, name: &str) -> String {
        match self {
            HotSpot | Art => format!("Class {class} does not have member field '{of_type} {name}'"),
            OpenJ9 => format!("{class}.{name}"),
        }
    }

    pub(crate) fn not_initialized(self, class: &str) -> String {
        match self {
            HotSpot => format!("Could not initialize class {}", shown(class)),
            Art => shown(class),
            OpenJ9 => format!("{} (initialization failure)", shown(class)),
        }
    }

    /// Whether a class could have this name. OpenJ9 asks no loader for a name that is empty or has a character that a name
    /// can't have, but does ask one for what `[L;` holds, whose name is empty.
    pub(crate) fn is_name(self, name: &str) -> bool {
        match self {
            HotSpot | Art => is_name(name),
            OpenJ9 => match name.trim_start_matches('[') {
                of if of.len() == name.len() => !of.is_empty() && !of.contains([';', '[']),
                of => of == "L;" || is_name(name),
            },
        }
    }

    /// What is said of a class that is above itself.
    pub(crate) fn circular(self, class: &str) -> Option<String> {
        match self {
            HotSpot => Some(plain(class)),
            // What Android says then isn't held against a real one.
            OpenJ9 | Art => None,
        }
    }

    /// So many frames of a trace are kept: HotSpot's MaxJavaStackTraceDepth.
    pub(crate) fn frames_of_a_trace(self) -> usize {
        match self {
            HotSpot => 1024,
            OpenJ9 | Art => usize::MAX,
        }
    }

    /// The first thread's own number, and from where on the others are counted: before them came the JVM's own, its compiler's, its
    /// collector's and others, that aren't here. None: as in the JDK's code.
    pub(crate) fn thread_ids(self) -> Option<(i64, i64)> {
        match self {
            OpenJ9 => Some((2, 24)),
            HotSpot | Art => None,
        }
    }

    /// A system property that only HotSpot has.
    pub(crate) fn lacks(self, property: &str) -> bool {
        match self {
            OpenJ9 => matches!(property, "java.vm.compressedOopsMode" | "sun.management.compiler"),
            HotSpot | Art => false,
        }
    }

    /// A system property that a program can't be given another value of: `-D` with its name changes nothing.
    pub(crate) fn keeps_property(self, name: &str) -> bool {
        let of_both = [
            "java.vm.info",
            "java.vm.name",
            "java.vm.specification.name",
            "java.vm.specification.vendor",
            "java.vm.specification.version",
            "java.vm.vendor",
            "java.vm.version",
            "jdk.debug",
        ];
        let own: &[&str] = match self {
            HotSpot | Art => &["java.vm.compressedOopsMode", "sun.management.compiler"],
            OpenJ9 => &[
                "com.ibm.oti.shared.enabled",
                "com.ibm.oti.vm.library.version",
                "com.ibm.system.agent.path",
                "java.fullversion",
                "jdk.extensions.name",
                "jdk.extensions.version",
                "openj9.compiler",
                "openjdk.methodhandles",
            ],
        };
        of_both.contains(&name) || own.contains(&name)
    }

    /// What a JVM says of itself, where it isn't as HotSpot. The version is the JDK's whole one.
    pub(crate) fn properties(
        self,
        version: &str,
        released: &BTreeMap<String, String>,
        architecture: &str,
        classes: ClassLibrary,
    ) -> Vec<(&'static str, String)> {
        match self {
            // Android's library asks its runtime for them in a way of its own, and never comes here.
            HotSpot | Art => return vec![],
            OpenJ9 => {}
        }
        let jdk = version.split(['.', '+']).next().unwrap_or("21");
        let is_17 = jdk == "17";
        // Without what stands after the build's number.
        let build = version.find('+').and_then(|at| Some(at + version[at..].find('-')?)).unwrap_or(version.len());
        // Its file `release` has from which sources it was built: `OpenJDK:158b0d9a086 OpenJ9:08323841f4c`.
        let sources = released.get("SOURCE").map_or("", |s| s);
        let source = |of: &str| sources.split(' ').find_map(|s| s.strip_prefix(of)?.strip_prefix(':'));
        let parts = match (source("OpenJ9"), source("OMR"), source("OpenJDK")) {
            (Some(own), Some(omr), Some(library)) => {
                let of = &version[..build];
                format!("OpenJ9   - {own}\nOMR      - {omr}\nJCL      - {library} based on jdk-{of}")
            }
            _ => "OpenJ9   - 0.63.1".into(),
        };
        let own_version = released.get("JVM_VERSION").filter(|v| v.contains("openj9")).cloned();
        // Simple: a real one has the date and the number of its build before the brackets.
        let info =
            format!("JRE {jdk} Linux {architecture}-64-Bit Compressed References (JIT enabled, AOT enabled)\n{parts}");
        let is_big = ByteOrder::of(architecture).is_big();
        let is_semeru = match classes {
            ClassLibrary::Semeru => true,
            ClassLibrary::OpenJdk | ClassLibrary::Android => false,
        };
        let mut all = vec![
            ("java.vm.name", "Eclipse OpenJ9 VM".into()),
            ("java.vm.vendor", "Eclipse OpenJ9".into()),
            ("java.vm.version", own_version.unwrap_or_else(|| format!("{}-openj9-0.63.1", &version[..build]))),
        ];
        // Its own library puts the version before it.
        all.push(("java.fullversion", if is_semeru { info.clone() } else { format!("{version}\n{info}") }));
        all.push(("java.vm.info", info));
        all.push(("sun.boot.library.path", OF_OPENJ9.into()));
        let others = [
            (if is_17 { "java.compiler" } else { "openj9.compiler" }, "j9jit29"),
            ("com.ibm.cpu.endian", if is_big { "big" } else { "little" }),
            ("com.ibm.oti.shared.enabled", "false"),
            ("com.ibm.oti.vm.library.version", "29"),
            ("com.ibm.util.extralibs.properties", ""),
            ("com.ibm.vm.bitmode", "64"),
            ("ibm.signalhandling.rs", "false"),
            ("ibm.signalhandling.sigchain", "true"),
            ("ibm.signalhandling.sigint", "true"),
            ("java.lang.invoke.VarHandle.VAR_HANDLE_GUARDS", "false"),
            ("openjdk.methodhandles", "true"),
            ("sun.nio.PageAlignDirectMemory", "false"),
        ];
        all.extend(others.map(|(name, value)| (name, value.into())));
        all.push(("com.ibm.jcl.checkClassPath", "".into()));
        all.push(("com.ibm.oti.vm.bootstrap.library.path", OF_OPENJ9.into()));
        all.push(("com.ibm.system.agent.path", "/jdk/lib".into()));
        if is_semeru {
            // Those of a Linux with X11, which its library sets without a look at whether there is a screen.
            let of_awt = [
                ("awt.toolkit", "sun.awt.X11.XToolkit"),
                ("java.awt.fonts", ""),
                ("java.awt.graphicsenv", "sun.awt.X11GraphicsEnvironment"),
                ("java.awt.printerjob", "sun.print.PSPrinterJob"),
            ];
            all.extend(of_awt.map(|(name, value)| (name, value.into())));
            if let Some(version) = released.get("IMPLEMENTOR_VERSION") {
                all.push(("jdk.extensions.name", "Extensions for OpenJDK for Eclipse OpenJ9".into()));
                all.push(("jdk.extensions.version", version.clone()));
            }
        }
        all
    }
}
