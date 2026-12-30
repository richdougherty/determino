//! How long addresses are, and what follows from it.

use crate::mapped;
use serde::{Deserialize, Serialize};

/// How long an address is: that of a JVM for processors with 64 bits, or with 32.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Width {
    #[default]
    Bits64,
    Bits32,
}

impl Width {
    /// What is before an object's fields: its mark, as long as an address, and its class, 4 bytes.
    pub fn header(self) -> u32 {
        match self {
            Width::Bits64 => 12,
            Width::Bits32 => 8,
        }
    }

    /// How many bytes an address has. References have 4 with either.
    pub fn address(self) -> i64 {
        match self {
            Width::Bits64 => 8,
            Width::Bits32 => 4,
        }
    }

    /// Where the addresses of mapped files begin.
    pub fn files(self) -> u64 {
        match self {
            Width::Bits64 => mapped::FILES,
            Width::Bits32 => mapped::FILES_32,
        }
    }

    /// What is before an array's elements, each so long: that, and its length, 4 bytes. Elements of 8 bytes begin at a
    /// multiple of that.
    pub fn before(self, each: u8) -> u32 {
        (self.header() + 4).next_multiple_of(each as u32)
    }
}
