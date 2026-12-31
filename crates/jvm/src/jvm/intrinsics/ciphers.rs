//! What HotSpot's code for ciphers makes of a block: AES (FIPS 197), GHASH (NIST SP 800-38D), ChaCha20 and Poly1305 (RFC 8439).

use crate::jvm::intrinsics::rows::Row;
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ty};
use serde::{Deserialize, Serialize};
use Ins::*;

/// Of [rows](crate::jvm::intrinsics::rows), the last on top, it makes another.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Cipher {
    /// Where to, a block and the words of the key: the block encrypted.
    Encrypt,
    /// The same with the words as the JDK has them for this: the last round's are first.
    Decrypt,
    /// The hash key, the state and a block: the next state. The key's row stays.
    Ghash,
    /// Where to, and 16 words: 64 bytes that a text is mixed with.
    ChaCha20,
    /// The key, the sum and a block, the first two each in five parts of 26 bits: the next sum. The key's row stays.
    Poly1305,
}

impl Cipher {
    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots) {
        let bytes = |all: &[u8]| all.iter().map(|b| *b as u64).collect::<Vec<_>>();
        match self {
            Cipher::Encrypt | Cipher::Decrypt => {
                let key = slots.take_row(jvm, Element::Int);
                slots.leave(2);
                let block = block(slots, jvm);
                let made = if self == Cipher::Encrypt { encrypted(block, &key) } else { decrypted(block, &key) };
                slots.give_row(jvm, Element::Byte, &bytes(&made));
            }
            Cipher::ChaCha20 => {
                let state = slots.take_row(jvm, Element::Int);
                slots.leave(2);
                slots.give_row(jvm, Element::Byte, &bytes(&chacha20(std::array::from_fn(|i| state[i] as u32))));
            }
            Cipher::Ghash | Cipher::Poly1305 => {
                let block = block(slots, jvm);
                let state = slots.take_row(jvm, Element::Wide);
                // The state's array and index stand over the key's row.
                let key = slots.row_under(jvm, Element::Wide, 2);
                let new = match self {
                    Cipher::Ghash => ghash([state[0], state[1]], [key[0], key[1]], block).to_vec(),
                    _ => poly1305(&state, &key, block).to_vec(),
                };
                slots.give_row(jvm, Element::Wide, &new);
            }
        }
    }
}

fn block(slots: &mut Slots, jvm: &Jvm) -> [u8; 16] {
    let row = slots.take_row(jvm, Element::Byte);
    slots.leave(2);
    std::array::from_fn(|i| row[i] as u8)
}

impl Jvm {
    /// `implEncryptBlock(byte[] in, int inOffset, byte[] out, int outOffset)` of the class with the key's words, and the same
    /// for decrypting. The modes for more than one block are the JDK's Java code, which calls these.
    pub(crate) fn aes_block(&mut self, method: &str) -> Vec<Ins> {
        let kind = if method.contains("Encrypt") { Cipher::Encrypt } else { Cipher::Decrypt };
        // From 26 on one class has the words for both, and another name.
        const LATER: &str = "com/sun/crypto/provider/AES_Crypt";
        let (class, words) = match (self.class_names.contains_key(LATER), kind) {
            (true, Cipher::Encrypt) => (LATER, "sessionKe"),
            (true, _) => (LATER, "sessionKd"),
            _ => ("com/sun/crypto/provider/AESCrypt", "K"),
        };
        let mut code = Code::new(&[Local(3), Local(4), Local(1), Local(2), Const(16), Const(0)]);
        code.add(&[Ins::Row(Row::Load(Element::Byte)), Local(0), self.get(class, words, "[I")]);
        code.add(&[SetLocal(5), Local(5), Const(0), Local(5), Length, Const(0), Ins::Row(Row::Load(Element::Int))]);
        code.add(&[Ins::Cipher(kind), Const(0), Ins::Row(Row::Store(Element::Byte)), Return]).end()
    }

    /// `implChaCha20Block(int[] state, byte[] to)`. HotSpot's code can make more than one block at once, and says so; this
    /// makes one, as Java's.
    pub(crate) fn chacha20_block(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[Local(1), Const(0), Local(0), Const(0), Const(16), Const(0)]);
        code.add(&[Ins::Row(Row::Load(Element::Int)), Ins::Cipher(Cipher::ChaCha20), Const(0)]);
        code.add(&[Ins::Row(Row::Store(Element::Byte)), Const(64), ReturnValue]).end()
    }

    /// `GHASH.processBlocks(byte[] data, int from, int blocks, long[] state, long[] key)`, and `Poly1305`'s
    /// `processMultipleBlocks(byte[] input, int from, int bytes, long[] sum, long[] key)`, which has an object before these.
    pub(crate) fn blocks_into_a_state(&mut self, kind: Cipher) -> Vec<Ins> {
        let (first, words, each) = if kind == Cipher::Ghash { (0, 2, 1) } else { (1, 5, 16) };
        let [data, from, left, state, key] = [0, 1, 2, 3, 4].map(|i| first + i);
        let words = [Const(0), Const(words), Const(0), Ins::Row(Row::Load(Element::Wide))];
        let mut code = Code::new(&[Local(key)]);
        code.add(&words).add(&[Local(state)]).add(&words);
        code.mark(0).add(&[Local(left), Const(each), Do(Ty::Int, self::Do::Sub), If(self::If::Lt, label(1))]);
        code.add(&[Local(data), Local(from), Const(16), Const(0), Ins::Row(Row::Load(Element::Byte))]);
        code.add(&[Ins::Cipher(kind), Inc(from, 16), Inc(left, -each as i16), Goto(label(0))]);
        code.mark(1).add(&[Const(0), Ins::Row(Row::Store(Element::Wide)), Return]).end()
    }
}

/// Twice this, in the field of AES.
const fn doubled(b: u8) -> u8 {
    (b << 1) ^ ((b >> 7) * 0x1b)
}

/// What a byte becomes, and the way back: its inverse in the field, and then so many of its bits together.
const BOXES: ([u8; 256], [u8; 256]) = {
    let (mut there, mut back) = ([0; 256], [0; 256]);
    // All but 0 are powers of 3, and the inverse of a power is that of its negative: 1/3 is 0xf6.
    let (mut p, mut q, mut n) = (1u8, 1u8, 0);
    while n < 255 {
        let s = q ^ q.rotate_left(1) ^ q.rotate_left(2) ^ q.rotate_left(3) ^ q.rotate_left(4) ^ 0x63;
        there[p as usize] = s;
        back[s as usize] = p;
        p = p ^ doubled(p);
        q ^= q << 1;
        q ^= q << 2;
        q ^= q << 4;
        q ^= (q >> 7) * 0x09;
        n += 1;
    }
    there[0] = 0x63;
    back[0x63] = 0;
    (there, back)
};

/// With four words of the key, from the one of this number.
fn mixed(block: &mut [u8; 16], key: &[u64], from: usize) {
    for (i, b) in block.iter_mut().enumerate() {
        *b ^= (key[from + i / 4] as u32).to_be_bytes()[i % 4];
    }
}

/// Each column by the matrix that these four go around in.
fn columns(block: &mut [u8; 16], by: [u8; 4]) {
    let times = |b: u8, n: u8| (0..4).fold((0, b), |(sum, b), i| (sum ^ ((n >> i & 1) * b), doubled(b))).0;
    for c in block.chunks_exact_mut(4) {
        let old: [u8; 4] = std::array::from_fn(|i| c[i]);
        (0..4).for_each(|i| c[i] = (0..4).fold(0, |sum, j| sum ^ times(old[j], by[(j + 4 - i) % 4])));
    }
}

fn encrypted(mut b: [u8; 16], key: &[u64]) -> [u8; 16] {
    mixed(&mut b, key, 0);
    for from in (4..key.len()).step_by(4) {
        // The row of each goes left by its number.
        let old = b;
        b = std::array::from_fn(|i| BOXES.0[old[(i + 4 * (i % 4)) % 16] as usize]);
        if from + 4 < key.len() {
            columns(&mut b, [2, 3, 1, 1]);
        }
        mixed(&mut b, key, from);
    }
    b
}

fn decrypted(mut b: [u8; 16], key: &[u64]) -> [u8; 16] {
    mixed(&mut b, key, 4);
    for from in (8..=key.len()).step_by(4) {
        let old = b;
        b = std::array::from_fn(|i| BOXES.1[old[(i + 12 * (i % 4)) % 16] as usize]);
        if from < key.len() {
            columns(&mut b, [14, 11, 13, 9]);
            mixed(&mut b, key, from);
        }
    }
    mixed(&mut b, key, 0);
    b
}

fn ghash(state: [u64; 2], key: [u64; 2], block: [u8; 16]) -> [u64; 2] {
    let whole = |w: [u64; 2]| (w[0] as u128) << 64 | w[1] as u128;
    let x = whole(state) ^ u128::from_be_bytes(block);
    let (mut sum, mut v) = (0, whole(key));
    for i in (0..128).rev() {
        if x >> i & 1 == 1 {
            sum ^= v;
        }
        v = (v >> 1) ^ ((v & 1) * (0xe1 << 120));
    }
    [(sum >> 64) as u64, sum as u64]
}

fn chacha20(state: [u32; 16]) -> [u8; 64] {
    let mut s = state;
    let mut quarter = |a: usize, b: usize, c: usize, d: usize| {
        for (x, y, z, by) in [(a, b, d, 16), (c, d, b, 12), (a, b, d, 8), (c, d, b, 7)] {
            s[x] = s[x].wrapping_add(s[y]);
            s[z] = (s[z] ^ s[x]).rotate_left(by);
        }
    };
    for _ in 0..10 {
        (0..4).for_each(|i| quarter(i, 4 + i, 8 + i, 12 + i));
        (0..4).for_each(|i| quarter(i, 4 + (i + 1) % 4, 8 + (i + 2) % 4, 12 + (i + 3) % 4));
    }
    std::array::from_fn(|i| s[i / 4].wrapping_add(state[i / 4]).to_le_bytes()[i % 4])
}

/// Numbers modulo 2¹³⁰ - 5, in five parts of 26 bits. The JDK's parts can be larger, or less than 0.
fn parts(mut p: [i64; 5]) -> [i64; 5] {
    for _ in 0..3 {
        let mut over = 0;
        for part in &mut p {
            *part += over;
            over = *part >> 26;
            *part &= 0x3ff_ffff;
        }
        p[0] += 5 * over;
    }
    p
}

fn poly1305(sum: &[u64], key: &[u64], block: [u8; 16]) -> [u64; 5] {
    let of = |all: &[u64]| parts(std::array::from_fn(|i| all[i] as i64));
    let (mut a, r) = (of(sum), of(key));
    let n = u128::from_le_bytes(block);
    for (i, part) in a.iter_mut().enumerate() {
        // And a 1 behind the block.
        *part += (n >> (26 * i) & 0x3ff_ffff) as i64 | ((i == 4) as i64) << 24;
    }
    let product =
        std::array::from_fn(|i| (0..5).map(|j| a[j] * if j <= i { r[i - j] } else { 5 * r[5 + i - j] }).sum());
    parts(product).map(|p| p as u64)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The examples that go with their definitions.
    #[test]
    fn a_block_gives_what_the_definitions_say() {
        // FIPS 197, B: the key's first words and its last.
        assert_eq!((BOXES.0[0x53], BOXES.1[0xed]), (0xed, 0x53));
        // NIST SP 800-38D's test case 2: the key is what AES makes of zeros, and the block the text's.
        let key = [0x66e9_4bd4_ef8a_2c3b, 0x884c_fa59_ca34_2b2e];
        let block = 0x0388_dace_60b6_a392_f328_c2b9_71b2_fe78u128.to_be_bytes();
        assert_eq!(ghash([0; 2], key, block), [0x5e2e_c746_9170_6288, 0x2c85_b068_5353_deb7]);
        // RFC 8439, 2.3.2.
        let words = [0x6170_7865, 0x3320_646e, 0x7962_2d32, 0x6b20_6574];
        let state = std::array::from_fn(|i| match i {
            0..4 => words[i],
            4..12 => u32::from_le_bytes(std::array::from_fn(|j| (4 * (i - 4) + j) as u8)),
            12 => 1,
            13 => 0x0900_0000,
            14 => 0x4a00_0000,
            _ => 0,
        });
        assert_eq!(chacha20(state)[..4], [0x10, 0xf1, 0xe7, 0xe4]);
    }
}
