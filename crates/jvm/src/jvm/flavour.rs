//! Which JVM runs the JDK's classes: HotSpot, or OpenJ9 as in IBM Semeru. What an OpenJ9 does of its own is all here, or in the
//! function of [`Flavour`] that the code asks by name.
//!
//! The JDK's classes are HotSpot's for both, with OpenJ9's rules under them. OpenJ9 has some classes of its own in their
//! place; what a program sees of those is made here where it is known, and else is among the limits.
//!
//! The texts were seen on Semeru 21.0.13 and 25.0.5 with OpenJ9 0.63.

use crate::jvm::loaders::{is_name, plain, shown};
use crate::jvm::Trouble;
use crate::memory::width::ByteOrder;
use crate::quirks::Quirk;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Flavour {
    #[default]
    HotSpot,
    OpenJ9,
}

use Flavour::*;

pub(crate) const INDEX: &str = "java/lang/ArrayIndexOutOfBoundsException";
const STORE: &str = "java/lang/ArrayStoreException";
/// Where its JVM has its own libraries.
pub(crate) const OF_OPENJ9: &str = "/jdk/lib/default:/jdk/lib";

impl Flavour {
    pub fn named(name: &str) -> Result<Flavour, String> {
        match name {
            "hotspot" => Ok(HotSpot),
            "openj9" => Ok(OpenJ9),
            _ => Err(format!("there is no JVM {name}, but hotspot and openj9")),
        }
    }

    pub fn name(self) -> &'static str {
        match self {
            HotSpot => "hotspot",
            OpenJ9 => "openj9",
        }
    }

    /// Whether a monitor that a thread waits for is told among those it has, if it took it more than once.
    pub fn tells_what_it_waits_for_again(self) -> bool {
        self == HotSpot
    }

    /// Whether the monitor of a synchronized method that a thread waits to enter is told among those it has.
    pub fn tells_what_it_enters(self) -> bool {
        self == OpenJ9
    }

    /// Whether who waits for a thread of a deadlock is always among the deadlocked: in HotSpot it hangs on the order.
    pub fn tells_who_waits_for_a_circle(self) -> bool {
        self == OpenJ9
    }

    /// Whether this JVM can have it. Those of a system are none of its own.
    pub fn can_have(self, quirk: Quirk) -> bool {
        quirk.is_openj9s() == (self == OpenJ9)
    }

    fn or(self, hotspot: &str, openj9: Option<&str>) -> Option<String> {
        match self {
            HotSpot => Some(hotspot.into()),
            OpenJ9 => openj9.map(Into::into),
        }
    }

    pub(crate) fn by_zero(self) -> Trouble {
        Trouble::Throw("java/lang/ArithmeticException", self.or("/ by zero", Some("divide by zero")))
    }

    pub(crate) fn no_index(self, i: i64, length: u32) -> Trouble {
        let text = match self {
            HotSpot => format!("Index {i} out of bounds for length {length}"),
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

    pub(crate) fn not_owner(self) -> Option<String> {
        self.or("current thread is not owner", None)
    }

    pub(crate) fn sleep_interrupted(self) -> Option<&'static str> {
        (self == HotSpot).then_some("sleep interrupted")
    }

    pub(crate) fn not_cloneable(self, class: String) -> Option<String> {
        self.or(&class, None)
    }

    /// The whole of what it says of a cast, by the names of the two classes; none: HotSpot's, that goes on with modules and loaders.
    pub(crate) fn no_cast(self, from: &str, to: &str) -> Option<String> {
        (self == OpenJ9).then(|| format!("{from} incompatible with {to}"))
    }

    /// `external`: as HotSpot shows it, `int A.b(long)`; `short`: `b(J)I`.
    pub(crate) fn no_native(self, external: &str, class: &str, short: &str) -> String {
        match self {
            HotSpot => format!("'{external}'"),
            OpenJ9 => format!("{class}.{short}"),
        }
    }

    pub(crate) fn no_field(self, class: &str, of_type: &str, name: &str) -> String {
        match self {
            HotSpot => format!("Class {class} does not have member field '{of_type} {name}'"),
            OpenJ9 => format!("{class}.{name}"),
        }
    }

    pub(crate) fn not_initialized(self, class: &str) -> String {
        match self {
            HotSpot => format!("Could not initialize class {}", shown(class)),
            OpenJ9 => format!("{} (initialization failure)", shown(class)),
        }
    }

    /// Whether a class could have this name. OpenJ9 asks no loader for a name that is empty or has a character that a name
    /// can't have, but does ask one for what `[L;` holds, whose name is empty.
    pub(crate) fn is_name(self, name: &str) -> bool {
        match self {
            HotSpot => is_name(name),
            OpenJ9 => match name.trim_start_matches('[') {
                of if of.len() == name.len() => !of.is_empty() && !of.contains([';', '[']),
                of => of == "L;" || is_name(name),
            },
        }
    }

    /// What is said of a class that is above itself.
    pub(crate) fn circular(self, class: &str) -> Option<String> {
        (self == HotSpot).then(|| plain(class))
    }

    /// What an initializer threw is kept as it is, for who comes to the class later. HotSpot keeps a new object that tells of it.
    pub(crate) fn keeps_what_an_initializer_threw(self) -> bool {
        self == OpenJ9
    }

    /// In the words on what was null, `String` and `Object` stand without their package.
    pub(crate) fn shortens_names(self) -> bool {
        self == HotSpot
    }

    /// So many frames of a trace are kept: HotSpot's MaxJavaStackTraceDepth.
    pub(crate) fn frames_of_a_trace(self) -> usize {
        match self {
            HotSpot => 1024,
            OpenJ9 => usize::MAX,
        }
    }

    pub(crate) fn hashes_can_be_below_zero(self) -> bool {
        self == OpenJ9
    }

    /// Reflection gives methods and constructors as the class file has them. HotSpot's order comes from where their names are
    /// in memory.
    pub(crate) fn gives_methods_in_order(self) -> bool {
        self == OpenJ9
    }

    /// The first thread's own number, and from where on the others are counted: before them came the JVM's own, its compiler's, its
    /// collector's and others, that aren't here. None: as in the JDK's code.
    pub(crate) fn thread_ids(self) -> Option<(i64, i64)> {
        (self == OpenJ9).then_some((2, 24))
    }

    /// Who lets a monitor go chooses whom it will wake before that, and wakes it after; by then that one may wait on something
    /// else, and wakes from that.
    pub(crate) fn can_wake_too_late(self) -> bool {
        self == HotSpot
    }

    /// Its compiler has a method as a list of statements, and not as a graph in which loads and stores float: stores stay in
    /// their order, and a load is made where its value is first asked for, if nothing holds it before that.
    pub(crate) fn compiles_statements(self) -> bool {
        self == OpenJ9
    }

    /// A quick compiler runs first, that differs from the other in what others can see.
    pub fn has_a_quick_compiler(self) -> bool {
        self == HotSpot
    }

    /// A system property that only HotSpot has.
    pub(crate) fn lacks(self, property: &str) -> bool {
        self == OpenJ9 && matches!(property, "java.vm.compressedOopsMode" | "sun.management.compiler")
    }

    /// What a JVM says of itself, where it isn't as HotSpot. The version is the JDK's whole one.
    pub(crate) fn properties(
        self,
        version: &str,
        released: &BTreeMap<String, String>,
        architecture: &str,
        is_semeru: bool,
    ) -> Vec<(&'static str, String)> {
        if self == HotSpot {
            return vec![];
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
        // Simple: a real one has the date and the number of its build before the brackets.
        let info =
            format!("JRE {jdk} Linux {architecture}-64-Bit Compressed References (JIT enabled, AOT enabled)\n{parts}");
        let is_big = ByteOrder::of(architecture).is_big();
        let mut all = vec![
            ("java.vm.name", "Eclipse OpenJ9 VM".into()),
            ("java.vm.vendor", "Eclipse OpenJ9".into()),
            ("java.vm.version", format!("{}-openj9-0.63.1", &version[..build])),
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
