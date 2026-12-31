//! How long addresses are, and what follows from it; and which byte of a number is first.

use crate::mapped;
use serde::{Deserialize, Serialize};

/// How long an address is: that of a JVM for processors with 64 bits, or with 32.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Width {
    #[default]
    Bits64,
    Bits32,
}

/// Which byte of a number has the lowest address: of the processors here, only s390x's is the highest one.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum ByteOrder {
    #[default]
    Little,
    Big,
}

impl ByteOrder {
    /// Of a processor, by the name that Java has for it.
    pub fn of(architecture: &str) -> ByteOrder {
        if architecture == "s390x" {
            ByteOrder::Big
        } else {
            ByteOrder::Little
        }
    }

    pub fn is_big(self) -> bool {
        self == ByteOrder::Big
    }

    /// What the lowest bytes of a number, so many, are in the other order, without a sign. Where the lowest byte is first:
    /// the number itself. So it makes of a loaded number what a little processor loads there, and back.
    #[inline]
    pub fn as_little(self, v: i64, size: u8) -> i64 {
        match self {
            ByteOrder::Little => v,
            ByteOrder::Big => ((v as u64).swap_bytes() >> (64 - 8 * size as u32)) as i64,
        }
    }

    /// The lowest bytes of a number, so many up to 8, as they are in memory.
    pub fn bytes(self, v: i64, size: usize) -> Vec<u8> {
        match self {
            ByteOrder::Little => v.to_le_bytes()[..size].to_vec(),
            ByteOrder::Big => v.to_be_bytes()[8 - size..].to_vec(),
        }
    }

    /// The number that these are, up to 8, without a sign.
    pub fn number(self, bytes: &[u8]) -> i64 {
        let mut all = [0; 8];
        all[..bytes.len()].copy_from_slice(bytes);
        self.as_little(i64::from_le_bytes(all), bytes.len() as u8)
    }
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
