//! Faults of the JVMs and systems that are emulated here, each by a name with which whoever drives switches it on or off.
//! A machine has those that its JDK's release and its system have. Whoever wants to know whether a program fails by one of
//! them switches that one off.
//!
//! A quirk goes from here, with its code, when nobody runs the releases any more that have it.

use crate::disk::system::System;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub enum Quirk {
    C1KeepsOwnStores,
    C2FirstFence,
    C2UnusedVolatileLoad,
    C2UnusedAdd,
    InterruptTakesNotify,
    PlatformThreadStranded,
    Arm32FinalFields,
    WindowsParkUntil,
    MacosSync,
    LinuxListenerEnd,
    Openj9RemoveNull,
    Openj9StoreOverFence,
    LargeCopyStreams,
    RiscvFullFence,
}

use Quirk::*;

/// Which machines have it.
enum Of {
    /// JDKs from this version on, until the first releases that have it no more: each for its own version, and the last
    /// for all versions after it, too.
    Jdk {
        system: Option<System>,
        from: u16,
        until: &'static [&'static [u16]],
    },
    System(System),
    /// All of OpenJ9's here.
    Openj9,
    /// OpenJ9's, of one level of its compiler only. The compiler here has no levels, so a machine has it only if asked.
    Openj9Asked,
    /// HotSpot's, on some processors, or where C2's code would be another than the pages here describe: only if asked.
    JdkAsked,
}

pub struct About {
    pub quirk: Quirk,
    pub name: &'static str,
    pub what: &'static str,
    /// Of upstream's own list, if it is there.
    pub ticket: &'static str,
    of: Of,
    /// The JDK versions for which the code here can do it, whether they have it or not.
    can: (u16, u16),
}

const ALL_JDKS: (u16, u16) = (21, u16::MAX);

pub const QUIRKS: [About; 14] = [
    About {
        quirk: C1KeepsOwnStores,
        name: "c1-keeps-own-stores",
        what: "C1 thinks after a volatile load still that fields hold what the method itself stored there before",
        ticket: "JDK-8391181",
        of: Of::Jdk { system: None, from: 21, until: &[&[28]] },
        can: ALL_JDKS,
    },
    About {
        quirk: C2FirstFence,
        name: "c2-first-fence",
        what: "on x86 and 32-bit ARM C2 leaves out a full fence if another or a volatile store comes soon after",
        ticket: "JDK-8379260",
        of: Of::Jdk { system: None, from: 21, until: &[&[27]] },
        can: ALL_JDKS,
    },
    About {
        quirk: C2UnusedVolatileLoad,
        name: "c2-unused-volatile-load",
        what: "C2 leaves out a volatile load whose value nobody uses, and keeps only a weaker barrier",
        ticket: "JDK-8394913",
        of: Of::Jdk { system: None, from: 21, until: &[] },
        can: ALL_JDKS,
    },
    About {
        quirk: C2UnusedAdd,
        name: "c2-unused-add",
        what: "on 64-bit ARM with atomic instructions C2's getAndAdd doesn't acquire if nobody uses what it gives",
        ticket: "JDK-8398834",
        of: Of::Jdk { system: None, from: 25, until: &[] },
        can: ALL_JDKS,
    },
    About {
        quirk: InterruptTakesNotify,
        name: "interrupt-takes-notify",
        what: "a notify can be lost to a thread that is interrupted at the same moment",
        ticket: "JDK-8369944",
        of: Of::Jdk { system: None, from: 21, until: &[&[26]] },
        can: (21, 21),
    },
    About {
        quirk: PlatformThreadStranded,
        name: "platform-thread-stranded",
        what: "a platform thread stays blocked at a free monitor, behind a virtual thread that gets no carrier",
        ticket: "JDK-8369019",
        of: Of::Jdk { system: None, from: 25, until: &[&[25, 0, 6], &[26]] },
        can: (22, u16::MAX),
    },
    About {
        quirk: Arm32FinalFields,
        name: "arm32-final-fields",
        what: "on 32-bit ARM the interpreter has no barrier after a constructor that sets final fields",
        ticket: "JDK-8333957",
        of: Of::Jdk { system: None, from: 25, until: &[] },
        can: (22, u16::MAX),
    },
    About {
        quirk: WindowsParkUntil,
        name: "windows-park-until",
        what: "on Windows parkUntil with a time that is over leaves the thread's permit",
        ticket: "",
        of: Of::Jdk { system: Some(System::Windows), from: 21, until: &[] },
        can: ALL_JDKS,
    },
    About {
        quirk: MacosSync,
        name: "macos-sync",
        what: "on macOS only FileChannel.force makes a file safe; FileDescriptor.sync, \"rwd\", \"rws\" and mapped files' force don't",
        ticket: "",
        of: Of::Jdk { system: Some(System::Mac), from: 21, until: &[] },
        can: ALL_JDKS,
    },
    About {
        quirk: LinuxListenerEnd,
        name: "linux-listener-end",
        what: "on Linux a client that connects while the listener closes can read a plain end before the reset",
        ticket: "",
        of: Of::System(System::Linux),
        can: ALL_JDKS,
    },
    About {
        quirk: Openj9RemoveNull,
        name: "openj9-remove-null",
        what: "ReferenceQueue.remove() gives null if another thread was quicker to take what it was woken for",
        ticket: "",
        of: Of::Openj9,
        can: ALL_JDKS,
    },
    About {
        quirk: Openj9StoreOverFence,
        name: "openj9-store-over-fence",
        what: "at its hot level OpenJ9's compiler leaves out a store that is written over behind a fence",
        ticket: "",
        of: Of::Openj9Asked,
        can: ALL_JDKS,
    },
    About {
        quirk: LargeCopyStreams,
        name: "large-copy-streams",
        what: "on x86 with AVX-512 a copy of 2.5 MB or more stores without waiting behind the thread's earlier stores",
        ticket: "",
        of: Of::JdkAsked,
        can: (25, u16::MAX),
    },
    About {
        quirk: RiscvFullFence,
        name: "riscv-full-fence",
        what: "on RISC-V a full fence in C2's code keeps only earlier stores before later loads",
        ticket: "JDK-8379260",
        of: Of::JdkAsked,
        can: (21, 26),
    },
];

impl Quirk {
    pub fn about(self) -> &'static About {
        QUIRKS.iter().find(|q| q.quirk == self).expect("each has a row")
    }

    pub fn named(name: &str) -> Result<Quirk, String> {
        let found = QUIRKS.iter().find(|q| q.name == name).map(|q| q.quirk);
        found.ok_or_else(|| {
            let all: Vec<_> = QUIRKS.iter().map(|q| q.name).collect();
            format!("there is no quirk {name}: {}", all.join(", "))
        })
    }

    /// Those of a JVM are in each JVM's state, the others in the machine's.
    pub fn is_the_systems(self) -> bool {
        matches!(self.about().of, Of::System(_))
    }

    /// Whether this JVM can have it.
    pub fn is_openj9s(self) -> bool {
        matches!(self.about().of, Of::Openj9 | Of::Openj9Asked)
    }

    /// Whether a machine with a JVM that can have it has it without being asked.
    pub fn is_from_the_start(self) -> bool {
        !matches!(self.about().of, Of::Openj9Asked | Of::JdkAsked)
    }

    /// Whether a real one has it: this release of HotSpot's JDK, as [25, 0, 5, 1], on this system.
    pub fn is_in(self, release: &[u16], on: System) -> bool {
        match self.about().of {
            Of::System(s) => s == on,
            // Not HotSpot's; see `Machine::has_jvm`.
            // Or it depends on the processor.
            Of::Openj9 | Of::Openj9Asked | Of::JdkAsked => false,
            Of::Jdk { system, from, until } => {
                let version = release.first().copied().unwrap_or(0);
                let is_mended = until.iter().any(|u| u[0] == version && release >= *u);
                let is_after = until.last().is_some_and(|u| version > u[0]);
                system.is_none_or(|s| s == on) && version >= from && !is_mended && !is_after
            }
        }
    }

    /// Can the machine here do it with this JDK, on this system?
    pub fn can_be_had(self, version: u16, on: System) -> bool {
        let about = self.about();
        let system = match about.of {
            Of::System(s) => Some(s),
            Of::Openj9 | Of::Openj9Asked | Of::JdkAsked => None,
            Of::Jdk { system, .. } => system,
        };
        system.is_none_or(|s| s == on) && (about.can.0..=about.can.1).contains(&version)
    }
}

/// The list, for a reader.
pub fn shown() -> String {
    let mut out = String::new();
    for q in &QUIRKS {
        out += &format!("{}{}{}\n  {}\n", q.name, if q.ticket.is_empty() { "" } else { ", " }, q.ticket, q.what);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_release_has_a_quirk_until_its_own_line_is_mended() {
        let has = |release: &[u16]| PlatformThreadStranded.is_in(release, System::Linux);
        assert!(!has(&[21, 0, 13, 1]));
        assert!(has(&[25]));
        assert!(has(&[25, 0, 5, 1]));
        assert!(!has(&[25, 0, 6]));
        assert!(!has(&[25, 0, 7, 1]));
        assert!(!has(&[26, 0, 2]));
        assert!(!has(&[27]));
        assert!(C1KeepsOwnStores.is_in(&[27, 0, 1], System::Mac));
        assert!(!C1KeepsOwnStores.is_in(&[29], System::Mac));
    }

    #[test]
    fn a_systems_quirks_are_there_only() {
        assert!(WindowsParkUntil.is_in(&[25], System::Windows));
        assert!(!WindowsParkUntil.is_in(&[25], System::Linux));
        assert!(LinuxListenerEnd.is_in(&[21], System::Linux));
        assert!(!LinuxListenerEnd.is_in(&[21], System::Mac));
    }

    #[test]
    fn each_quirk_has_one_row() {
        for q in &QUIRKS {
            assert_eq!(Quirk::named(q.name), Ok(q.quirk));
            assert_eq!(q.quirk.about().name, q.name);
        }
    }
}
