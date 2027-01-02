//! What the files of a JDK say of it: which version it is, for which system, and how long its processors' addresses are.

use crate::disk::system::System;
use crate::jvm::classfile::{ClassFile, Const, Member};
use crate::jvm::layout::Width;
use crate::jvm::version::Version;
pub use determino_base::modules::Image;
use determino_base::modules::WINDOWS;

/// An [`Image`] as a JDK.
pub trait Jdk {
    /// Which JDK's it is, by the version of its class files.
    fn version(&self) -> Option<Version>;

    /// Its whole version, as [25, 0, 5, 1]; empty if it doesn't say.
    fn release(&self) -> Vec<u16>;

    /// One of the texts that the build wrote into a class, by the name that it has there.
    fn says(&self, name: &str) -> Option<String>;

    /// How long the addresses of its processors are, which the build wrote into a class.
    fn width(&self) -> Width;

    /// Which system's it is, by a class that only that one has.
    fn system(&self) -> System;

    /// Whether it has OpenJ9's own class library, as IBM's Semeru has.
    fn is_semeru(&self) -> bool;
}

impl Jdk for Image {
    fn version(&self) -> Option<Version> {
        if self.is_androids() {
            return Some(Version::ANDROIDS);
        }
        let major = self.file("java/lang/Object.class")?.get(6..8)?;
        Some(Version(u16::from_be_bytes([major[0], major[1]]).checked_sub(44)?))
    }

    fn release(&self) -> Vec<u16> {
        self.says("VERSION_NUMBER").iter().flat_map(|t| t.split('.')).map_while(|n| n.parse().ok()).collect()
    }

    fn says(&self, name: &str) -> Option<String> {
        let class = ClassFile::read(self.file("java/lang/VersionProps.class")?).ok()?;
        let constant = class.fields.iter().find(|f| f.name == name)?.constant?;
        class.text(constant).ok().map(String::from)
    }

    fn width(&self) -> Width {
        let bits = || {
            let class = ClassFile::read(self.file("jdk/internal/util/PlatformProps.class")?).ok()?;
            let is = |f: &&Member| f.name == "TARGET_ARCH_BITS";
            class.get(class.fields.iter().find(is)?.constant?).ok().cloned()
        };
        if matches!(bits(), Some(Const::Int(32))) {
            Width::Bits32
        } else {
            Width::Bits64
        }
    }

    fn system(&self) -> System {
        if self.file("sun/nio/ch/KQueue.class").is_some() {
            System::Mac
        } else if self.file(WINDOWS).is_some() {
            System::Windows
        } else {
            System::Linux
        }
    }

    fn is_semeru(&self) -> bool {
        self.file("java/lang/J9VMInternals.class").is_some()
    }
}
