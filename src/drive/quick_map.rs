//! A hash map for keys of a few small numbers, such as a process and an address, that is asked at each access of a program. The standard
//! library's hash also withstands keys that somebody chose to collide, and takes several times as long.

use std::collections::HashMap;
use std::hash::{BuildHasherDefault, Hasher};

pub(super) type QuickMap<K, V> = HashMap<K, V, BuildHasherDefault<Mixes>>;

#[derive(Clone, Copy, Debug, Default)]
pub(super) struct Mixes(u64);

/// An odd number whose bits look random: 2^64 divided by the golden ratio.
const BY: u64 = 0x9e37_79b9_7f4a_7c15;

impl Hasher for Mixes {
    fn finish(&self) -> u64 {
        // A product's high bits depend on all of a number, its low ones on few; a table takes both ends.
        self.0 ^ self.0 >> 32
    }

    fn write(&mut self, bytes: &[u8]) {
        bytes.iter().for_each(|b| self.write_u64(*b as u64));
    }

    fn write_u64(&mut self, n: u64) {
        self.0 = (self.0.rotate_left(23) ^ n).wrapping_mul(BY);
    }

    fn write_u32(&mut self, n: u32) {
        self.write_u64(n as u64);
    }

    fn write_u8(&mut self, n: u8) {
        self.write_u64(n as u64);
    }

    fn write_i64(&mut self, n: i64) {
        self.write_u64(n as u64);
    }

    fn write_usize(&mut self, n: usize) {
        self.write_u64(n as u64);
    }

    fn write_isize(&mut self, n: isize) {
        self.write_u64(n as u64);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;
    use std::hash::{BuildHasher, Hash};

    fn hash(key: impl Hash) -> u64 {
        BuildHasherDefault::<Mixes>::default().hash_one(key)
    }

    /// A table takes the low bits for the place and the highest seven to tell the keys there apart. Addresses are multiples of 4 or 8.
    #[test]
    fn neighbouring_addresses_and_methods_are_spread_over_a_table() {
        let spread = |hashes: Vec<u64>| {
            let places: HashSet<u64> = hashes.iter().map(|h| h & 0xffff).collect();
            let tags: HashSet<u64> = hashes.iter().map(|h| h >> 57).collect();
            // At random it would be 41,427 of 65,536.
            assert!(places.len() > 38_000 && tags.len() == 128, "{} places, {} tags", places.len(), tags.len());
        };
        spread((0..0x10000u64).map(|n| hash(((0u32, 0u32), 451_584 + 4 * n))).collect());
        spread((0..0x10000u64).map(|n| hash((((0u32, 1u32), 16 * n), 8u8))).collect());
        spread((0..0x10000u32).map(|n| hash((3usize, Some((n / 64, n % 64)), true, false))).collect());
    }
}
