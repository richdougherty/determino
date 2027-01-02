//! Digests: what MD5, SHA-1, SHA-2 and SHA-3 make of a block, and of any number of bytes.

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Kind {
    Md5,
    Sha1,
    Sha224,
    Sha256,
    Sha384,
    Sha512,
}

impl Kind {
    /// How many bytes it gives.
    pub fn size(self) -> usize {
        KINDS[self as usize].2
    }

    pub fn of(self, bytes: &[u8]) -> Vec<u8> {
        Sum::of(self, bytes)
    }
}

/// By number from 1 on: its name, and how many bytes it gives.
pub const KINDS: [(&str, Kind, usize); 6] = [
    ("md5", Kind::Md5, 16),
    ("sha1", Kind::Sha1, 20),
    ("sha224", Kind::Sha224, 28),
    ("sha256", Kind::Sha256, 32),
    ("sha384", Kind::Sha384, 48),
    ("sha512", Kind::Sha512, 64),
];

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Sum {
    pub kind: Kind,
    state: Vec<u64>,
    /// What doesn't fill a block yet, and how many bytes there were.
    rest: Vec<u8>,
    count: u64,
}

impl Sum {
    pub fn new(kind: Kind) -> Sum {
        let old = [0x6745_2301, 0xefcd_ab89, 0x98ba_dcfe, 0x1032_5476, 0xc3d2_e1f0];
        // The bits behind the point of the square roots of the first primes, and of the next eight.
        let first = [
            0x6a09_e667_f3bc_c908,
            0xbb67_ae85_84ca_a73b,
            0x3c6e_f372_fe94_f82b,
            0xa54f_f53a_5f1d_36f1,
            0x510e_527f_ade6_82d1,
            0x9b05_688c_2b3e_6c1f,
            0x1f83_d9ab_fb41_bd6b,
            0x5be0_cd19_137e_2179u64,
        ];
        let second = [
            0xcbbb_9d5d_c105_9ed8,
            0x629a_292a_367c_d507,
            0x9159_015a_3070_dd17,
            0x152f_ecd8_f70e_5939,
            0x6733_2667_ffc0_0b31,
            0x8eb4_4a87_6858_1511,
            0xdb0c_2e0d_64f9_8fa7,
            0x47b5_481d_befa_4fa4u64,
        ];
        let state = match kind {
            Kind::Md5 => old[..4].to_vec(),
            Kind::Sha1 => old.to_vec(),
            Kind::Sha224 => second.iter().map(|n| n & 0xffff_ffff).collect(),
            Kind::Sha256 => first.iter().map(|n| n >> 32).collect(),
            Kind::Sha384 => second.to_vec(),
            Kind::Sha512 => first.to_vec(),
        };
        Sum { kind, state, rest: vec![], count: 0 }
    }

    pub fn block(&self) -> usize {
        if matches!(self.kind, Kind::Sha384 | Kind::Sha512) {
            128
        } else {
            64
        }
    }

    fn takes(&mut self, block: &[u8]) {
        let s = &self.state;
        let wide = |all: &[u32]| all.iter().map(|n| *n as u64).collect();
        self.state = match self.kind {
            Kind::Md5 => wide(&md5(std::array::from_fn(|i| s[i] as u32), block)),
            Kind::Sha1 => wide(&sha1(std::array::from_fn(|i| s[i] as u32), block)),
            Kind::Sha224 | Kind::Sha256 => wide(&sha256(std::array::from_fn(|i| s[i] as u32), block)),
            Kind::Sha384 | Kind::Sha512 => sha512(std::array::from_fn(|i| s[i]), block).to_vec(),
        };
    }

    pub fn adds(&mut self, bytes: &[u8]) {
        self.count += bytes.len() as u64;
        self.rest.extend(bytes);
        let (all, size) = (std::mem::take(&mut self.rest), self.block());
        let blocks = all.chunks_exact(size);
        self.rest = blocks.remainder().to_vec();
        blocks.for_each(|b| self.takes(b));
    }

    pub fn ends(mut self) -> Vec<u8> {
        let (size, bits) = (self.block(), self.count * 8);
        let is_old = self.kind == Kind::Md5;
        self.rest.push(0x80);
        let length = size / 8;
        let full = (self.rest.len() + length).next_multiple_of(size) - 8;
        self.rest.resize(full, 0);
        self.adds(&if is_old { bits.to_le_bytes() } else { bits.to_be_bytes() });
        let bytes: Vec<u8> = match self.kind {
            Kind::Md5 => self.state.iter().flat_map(|n| (*n as u32).to_le_bytes()).collect(),
            Kind::Sha384 | Kind::Sha512 => self.state.iter().flat_map(|n| n.to_be_bytes()).collect(),
            Kind::Sha1 | Kind::Sha224 | Kind::Sha256 => {
                self.state.iter().flat_map(|n| (*n as u32).to_be_bytes()).collect()
            }
        };
        bytes[..KINDS[self.kind as usize].2].to_vec()
    }

    pub fn of(kind: Kind, bytes: &[u8]) -> Vec<u8> {
        let mut sum = Sum::new(kind);
        sum.adds(bytes);
        sum.ends()
    }
}

/// A hash with a key (RFC 2104).
pub fn hmac(kind: Kind, key: &[u8], parts: &[&[u8]]) -> Vec<u8> {
    let (mut inner, mut outer) = with_key(kind, key);
    parts.iter().for_each(|p| inner.adds(p));
    outer.adds(&inner.ends());
    outer.ends()
}

pub fn with_key(kind: Kind, key: &[u8]) -> (Sum, Sum) {
    let (mut inner, mut outer) = (Sum::new(kind), Sum::new(kind));
    let mut key = if key.len() > inner.block() { Sum::of(kind, key) } else { key.to_vec() };
    key.resize(inner.block(), 0);
    inner.adds(&key.iter().map(|b| b ^ 0x36).collect::<Vec<_>>());
    outer.adds(&key.iter().map(|b| b ^ 0x5c).collect::<Vec<_>>());
    (inner, outer)
}

/// Any number of bytes that follow from a seed: what a library's own generator makes of what the system gave it.
pub struct Stream(Vec<u8>, u64);

impl Stream {
    pub fn new(seed: &[u8]) -> Stream {
        Stream(seed.to_vec(), 0)
    }

    pub fn takes(&mut self, size: usize) -> Vec<u8> {
        self.1 += 1;
        shake256(&[&self.0, &self.1.to_le_bytes()], size)
    }
}

/// As many bytes as are wanted, by the sponge of FIPS 202: how many bytes go in and out at once, and what stands behind the
/// input to keep the kinds apart.
pub fn sponge(rate: usize, behind: u8, parts: &[&[u8]], size: usize) -> Vec<u8> {
    let mut all = parts.concat();
    all.push(behind);
    all.resize(all.len().next_multiple_of(rate), 0);
    *all.last_mut().expect("at least one") |= 0x80;
    let mut state = all.chunks_exact(rate).fold([0; 25], sha3);
    let mut out = vec![];
    while out.len() < size {
        out.extend(state.iter().flat_map(|n| n.to_le_bytes()).take(rate));
        state = sha3(state, &[]);
    }
    out.truncate(size);
    out
}

pub fn shake128(parts: &[&[u8]], size: usize) -> Vec<u8> {
    sponge(168, 0x1f, parts, size)
}

pub fn shake256(parts: &[&[u8]], size: usize) -> Vec<u8> {
    sponge(136, 0x1f, parts, size)
}

pub fn sha3_256(parts: &[&[u8]]) -> Vec<u8> {
    sponge(136, 6, parts, 32)
}

pub fn sha3_512(parts: &[&[u8]]) -> Vec<u8> {
    sponge(72, 6, parts, 64)
}

/// The words of a block, the last byte of each first.
fn little(block: &[u8]) -> impl Iterator<Item = u32> + '_ {
    block.chunks_exact(4).map(|b| u32::from_le_bytes(b.try_into().expect("four")))
}

pub fn md5(state: [u32; 4], block: &[u8]) -> [u32; 4] {
    const TURNS: [[u32; 4]; 4] = [[7, 12, 17, 22], [5, 9, 14, 20], [4, 11, 16, 23], [6, 10, 15, 21]];
    let x: Vec<u32> = little(block).collect();
    let [mut a, mut b, mut c, mut d] = state;
    for i in 0..64 {
        let (f, k) = match i / 16 {
            0 => (b & c | !b & d, i),
            1 => (d & b | !d & c, 5 * i + 1),
            2 => (b ^ c ^ d, 3 * i + 5),
            _ => (c ^ (b | !d), 7 * i),
        };
        let sum = a.wrapping_add(f).wrapping_add(x[k % 16]).wrapping_add(SINES[i]);
        (a, d, c, b) = (d, c, b, b.wrapping_add(sum.rotate_left(TURNS[i / 16][i % 4])));
    }
    let new = [a, b, c, d];
    std::array::from_fn(|i| state[i].wrapping_add(new[i]))
}

pub fn sha1(state: [u32; 5], block: &[u8]) -> [u32; 5] {
    let mut w: Vec<u32> = little(block).map(u32::swap_bytes).collect();
    for i in 16..80 {
        w.push((w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16]).rotate_left(1));
    }
    let [mut a, mut b, mut c, mut d, mut e] = state;
    for (i, w) in w.iter().enumerate() {
        let (f, k) = match i / 20 {
            0 => (b & c | !b & d, 0x5a82_7999),
            1 => (b ^ c ^ d, 0x6ed9_eba1),
            2 => (b & c | b & d | c & d, 0x8f1b_bcdc),
            _ => (b ^ c ^ d, 0xca62_c1d6u32),
        };
        let next = a.rotate_left(5).wrapping_add(f).wrapping_add(e).wrapping_add(k).wrapping_add(*w);
        (e, d, c, b, a) = (d, c, b.rotate_left(30), a, next);
    }
    let new = [a, b, c, d, e];
    std::array::from_fn(|i| state[i].wrapping_add(new[i]))
}

/// The block into the first words of 25, and the permutation of all.
pub fn sha3(mut s: [u64; 25], block: &[u8]) -> [u64; 25] {
    for (word, b) in s.iter_mut().zip(block.chunks_exact(8)) {
        *word ^= u64::from_le_bytes(b.try_into().expect("eight"));
    }
    for constant in ROUNDS {
        let column: [u64; 5] = std::array::from_fn(|x| (0..5).fold(0, |c, y| c ^ s[x + 5 * y]));
        for (i, word) in s.iter_mut().enumerate() {
            *word ^= column[(i + 4) % 5] ^ column[(i + 1) % 5].rotate_left(1);
        }
        // Each goes to where another was, turned by one more each time.
        let (mut x, mut y, mut held) = (1, 0, s[1]);
        for t in 1..=24 {
            (x, y) = (y, (2 * x + 3 * y) % 5);
            let turned = held.rotate_left(t * (t + 1) / 2 % 64);
            held = std::mem::replace(&mut s[x + 5 * y], turned);
        }
        for row in s.chunks_exact_mut(5) {
            let old: [u64; 5] = std::array::from_fn(|i| row[i]);
            (0..5).for_each(|i| row[i] = old[i] ^ !old[(i + 1) % 5] & old[(i + 2) % 5]);
        }
        s[0] ^= constant;
    }
    s
}

/// 2³² times the sines of 1 to 64, without their signs and what is behind the point.
#[rustfmt::skip]
const SINES: [u32; 64] = [
    0xd76a_a478, 0xe8c7_b756, 0x2420_70db, 0xc1bd_ceee, 0xf57c_0faf, 0x4787_c62a,
    0xa830_4613, 0xfd46_9501, 0x6980_98d8, 0x8b44_f7af, 0xffff_5bb1, 0x895c_d7be,
    0x6b90_1122, 0xfd98_7193, 0xa679_438e, 0x49b4_0821, 0xf61e_2562, 0xc040_b340,
    0x265e_5a51, 0xe9b6_c7aa, 0xd62f_105d, 0x0244_1453, 0xd8a1_e681, 0xe7d3_fbc8,
    0x21e1_cde6, 0xc337_07d6, 0xf4d5_0d87, 0x455a_14ed, 0xa9e3_e905, 0xfcef_a3f8,
    0x676f_02d9, 0x8d2a_4c8a, 0xfffa_3942, 0x8771_f681, 0x6d9d_6122, 0xfde5_380c,
    0xa4be_ea44, 0x4bde_cfa9, 0xf6bb_4b60, 0xbebf_bc70, 0x289b_7ec6, 0xeaa1_27fa,
    0xd4ef_3085, 0x0488_1d05, 0xd9d4_d039, 0xe6db_99e5, 0x1fa2_7cf8, 0xc4ac_5665,
    0xf429_2244, 0x432a_ff97, 0xab94_23a7, 0xfc93_a039, 0x655b_59c3, 0x8f0c_cc92,
    0xffef_f47d, 0x8584_5dd1, 0x6fa8_7e4f, 0xfe2c_e6e0, 0xa301_4314, 0x4e08_11a1,
    0xf753_7e82, 0xbd3a_f235, 0x2ad7_d2bb, 0xeb86_d391,
];

/// What each round of SHA-3 turns over in the first word: FIPS 202, 3.2.5.
#[rustfmt::skip]
const ROUNDS: [u64; 24] = [
    0x0000_0000_0000_0001, 0x0000_0000_0000_8082, 0x8000_0000_0000_808a, 0x8000_0000_8000_8000,
    0x0000_0000_0000_808b, 0x0000_0000_8000_0001, 0x8000_0000_8000_8081, 0x8000_0000_0000_8009,
    0x0000_0000_0000_008a, 0x0000_0000_0000_0088, 0x0000_0000_8000_8009, 0x0000_0000_8000_000a,
    0x0000_0000_8000_808b, 0x8000_0000_0000_008b, 0x8000_0000_0000_8089, 0x8000_0000_0000_8003,
    0x8000_0000_0000_8002, 0x8000_0000_0000_0080, 0x0000_0000_0000_800a, 0x8000_0000_8000_000a,
    0x8000_0000_8000_8081, 0x8000_0000_0000_8080, 0x0000_0000_8000_0001, 0x8000_0000_8000_8008,
];

/// The rounds, which differ in the size of a word and in how far each is turned.
macro_rules! sha2 {
    ($name:ident, $word:ty, $rounds:literal, $k:expr, $big0:expr, $big1:expr, $small0:expr, $small1:expr) => {
        pub fn $name(state: [$word; 8], block: &[u8]) -> [$word; 8] {
            const SIZE: usize = size_of::<$word>();
            let turned = |x: $word, by: [u32; 3]| by.map(|n| x.rotate_right(n));
            let big = |x, by| turned(x, by).into_iter().fold(0, |a, b| a ^ b);
            // The last isn't turned, but moved.
            let small = |x: $word, by: [u32; 3]| x.rotate_right(by[0]) ^ x.rotate_right(by[1]) ^ x >> by[2];
            let mut w = [0; $rounds];
            for i in 0..$rounds {
                w[i] = match i {
                    0..16 => <$word>::from_be_bytes(block[i * SIZE..(i + 1) * SIZE].try_into().expect("a word")),
                    _ => small(w[i - 2], $small1)
                        .wrapping_add(w[i - 7])
                        .wrapping_add(small(w[i - 15], $small0))
                        .wrapping_add(w[i - 16]),
                };
            }
            let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut h] = state;
            for i in 0..$rounds {
                let one = h
                    .wrapping_add(big(e, $big1))
                    .wrapping_add(e & f ^ !e & g)
                    .wrapping_add($k(K[i]))
                    .wrapping_add(w[i]);
                let two = big(a, $big0).wrapping_add(a & b ^ a & c ^ b & c);
                (h, g, f, e, d, c, b, a) = (g, f, e, d.wrapping_add(one), c, b, a, one.wrapping_add(two));
            }
            let new = [a, b, c, d, e, f, g, h];
            std::array::from_fn(|i| state[i].wrapping_add(new[i]))
        }
    };
}

sha2!(sha256, u32, 64, |k: u64| (k >> 32) as u32, [2, 13, 22], [6, 11, 25], [7, 18, 3], [17, 19, 10]);
sha2!(sha512, u64, 80, |k: u64| k, [28, 34, 39], [14, 18, 41], [1, 8, 7], [19, 61, 6]);

/// The first 64 bits behind the point of the cube roots of the first 80 primes. SHA-256 takes the upper halves of the first 64.
#[rustfmt::skip]
const K: [u64; 80] = [
    0x428a_2f98_d728_ae22, 0x7137_4491_23ef_65cd, 0xb5c0_fbcf_ec4d_3b2f, 0xe9b5_dba5_8189_dbbc,
    0x3956_c25b_f348_b538, 0x59f1_11f1_b605_d019, 0x923f_82a4_af19_4f9b, 0xab1c_5ed5_da6d_8118,
    0xd807_aa98_a303_0242, 0x1283_5b01_4570_6fbe, 0x2431_85be_4ee4_b28c, 0x550c_7dc3_d5ff_b4e2,
    0x72be_5d74_f27b_896f, 0x80de_b1fe_3b16_96b1, 0x9bdc_06a7_25c7_1235, 0xc19b_f174_cf69_2694,
    0xe49b_69c1_9ef1_4ad2, 0xefbe_4786_384f_25e3, 0x0fc1_9dc6_8b8c_d5b5, 0x240c_a1cc_77ac_9c65,
    0x2de9_2c6f_592b_0275, 0x4a74_84aa_6ea6_e483, 0x5cb0_a9dc_bd41_fbd4, 0x76f9_88da_8311_53b5,
    0x983e_5152_ee66_dfab, 0xa831_c66d_2db4_3210, 0xb003_27c8_98fb_213f, 0xbf59_7fc7_beef_0ee4,
    0xc6e0_0bf3_3da8_8fc2, 0xd5a7_9147_930a_a725, 0x06ca_6351_e003_826f, 0x1429_2967_0a0e_6e70,
    0x27b7_0a85_46d2_2ffc, 0x2e1b_2138_5c26_c926, 0x4d2c_6dfc_5ac4_2aed, 0x5338_0d13_9d95_b3df,
    0x650a_7354_8baf_63de, 0x766a_0abb_3c77_b2a8, 0x81c2_c92e_47ed_aee6, 0x9272_2c85_1482_353b,
    0xa2bf_e8a1_4cf1_0364, 0xa81a_664b_bc42_3001, 0xc24b_8b70_d0f8_9791, 0xc76c_51a3_0654_be30,
    0xd192_e819_d6ef_5218, 0xd699_0624_5565_a910, 0xf40e_3585_5771_202a, 0x106a_a070_32bb_d1b8,
    0x19a4_c116_b8d2_d0c8, 0x1e37_6c08_5141_ab53, 0x2748_774c_df8e_eb99, 0x34b0_bcb5_e19b_48a8,
    0x391c_0cb3_c5c9_5a63, 0x4ed8_aa4a_e341_8acb, 0x5b9c_ca4f_7763_e373, 0x682e_6ff3_d6b2_b8a3,
    0x748f_82ee_5def_b2fc, 0x78a5_636f_4317_2f60, 0x84c8_7814_a1f0_ab72, 0x8cc7_0208_1a64_39ec,
    0x90be_fffa_2363_1e28, 0xa450_6ceb_de82_bde9, 0xbef9_a3f7_b2c6_7915, 0xc671_78f2_e372_532b,
    0xca27_3ece_ea26_619c, 0xd186_b8c7_21c0_c207, 0xeada_7dd6_cde0_eb1e, 0xf57d_4f7f_ee6e_d178,
    0x06f0_67aa_7217_6fba, 0x0a63_7dc5_a2c8_98a6, 0x113f_9804_bef9_0dae, 0x1b71_0b35_131c_471b,
    0x28db_77f5_2304_7d84, 0x32ca_ab7b_40c7_2493, 0x3c9e_be0a_15c9_bebc, 0x431d_67c4_9c10_0d4c,
    0x4cc5_d4be_cb3e_42b6, 0x597f_299c_fc65_7e2a, 0x5fcb_6fab_3ad6_faec, 0x6c44_198c_4a47_5817,
];

#[cfg(test)]
mod tests {
    use super::*;

    /// From FIPS 202: of nothing.
    #[test]
    fn a_sponge_gives_what_the_standard_says() {
        let begins = |all: Vec<u8>| all[..4].iter().map(|b| format!("{b:02x}")).collect::<String>();
        assert_eq!(begins(sha3_256(&[])), "a7ffc6f8");
        assert_eq!(begins(sha3_512(&[])), "a69f73cc");
        assert_eq!(begins(shake128(&[], 200)), "7f9c2ba4");
        assert_eq!(begins(shake256(&[], 32)), "46b9dd2b");
    }
}
