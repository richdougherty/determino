//! Numbers that look random and are the same in each run: made from a seed, and from what they are for.

/// Another number for each, by the salt (the end of SplitMix64).
pub(crate) fn mixed(salt: u64, n: u64) -> u64 {
    let mut n = n.wrapping_add(salt.wrapping_mul(0x9e37_79b9_7f4a_7c15));
    n = (n ^ n >> 30).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    n = (n ^ n >> 27).wrapping_mul(0x94d0_49bb_1331_11eb);
    n ^ n >> 31
}
