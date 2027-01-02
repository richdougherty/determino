//! What the options of a JVM switch on and off, each with what it is without them.

use super::assertions::Asserts;
use super::flavour::Flavour;
use super::version::Version;
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Choices {
    /// Whether finalizers run at all: `--finalization`.
    pub(crate) finalization: bool,
    /// `-XX:-CompactStrings`: each char of a String takes two bytes.
    pub(crate) compact_strings: bool,
    /// Which classes' assertions the options switch on.
    pub(crate) asserts: Asserts,
    /// `--enable-preview`.
    pub(crate) previews: bool,
    /// Classes of the program are verified: not with `-XX:-BytecodeVerificationRemote`.
    pub(crate) verifies: bool,
    /// `-XX:-RestrictContended`: `@Contended` counts in a program's classes too.
    pub(crate) contended_in_programs: bool,
    /// An object's class stands in the word that its monitor is in, and so its header has 8 bytes. HotSpot's.
    pub(crate) compact_headers: bool,
    /// `-XX:+UseBiasedLocking` and `-XX:+UseHeavyMonitors`, of HotSpot up to 17.
    pub(crate) biases_monitors: bool,
    pub(crate) has_heavy_monitors: bool,
    /// A class may come as a DEX file with that class alone. No JVM does this: it tries what `jvm/android/dalvik.rs` makes of one.
    pub(crate) reads_dex: bool,
}

impl Choices {
    pub(crate) fn of(flavour: Flavour, version: Version) -> Choices {
        let is_hotspot = match flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        Choices {
            finalization: true,
            compact_strings: true,
            asserts: Asserts::default(),
            previews: false,
            verifies: true,
            contended_in_programs: false,
            compact_headers: is_hotspot && version.compact_headers == Some(true),
            biases_monitors: false,
            has_heavy_monitors: false,
            reads_dex: false,
        }
    }
}
