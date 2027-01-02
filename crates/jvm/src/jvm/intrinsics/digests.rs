//! What a digest makes of one block: MD5 (RFC 1321), SHA-1 and SHA-2 (FIPS 180-4) and SHA-3 (FIPS 202).

use crate::jvm::intrinsics::rows::Row;
use crate::jvm::native::files::Code;
use crate::jvm::slots::Slots;
use crate::jvm::{Element, Ins, Jvm};
use determino_base::crypto::digests::{md5, sha1, sha256, sha3, sha512};
use serde::{Deserialize, Serialize};
use Ins::*;

/// From the row of a digest's words and that of a block's bytes behind it, it makes the row of its next words.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Digest {
    Md5,
    Sha1,
    /// SHA-256 and SHA-224.
    Sha256,
    /// SHA-512, SHA-384 and those that are cut from it.
    Sha512,
    /// SHA-3 of each length, which says how long a block is, and SHAKE.
    Sha3,
}

impl Digest {
    /// The JDK's class, how many words a digest has there, of what kind, and how long a block is if it is always the same.
    fn shape(self) -> (&'static str, usize, Element, Option<i64>) {
        match self {
            Digest::Md5 => ("sun/security/provider/MD5", 4, Element::Int, Some(64)),
            Digest::Sha1 => ("sun/security/provider/SHA", 5, Element::Int, Some(64)),
            Digest::Sha256 => ("sun/security/provider/SHA2", 8, Element::Int, Some(64)),
            Digest::Sha512 => ("sun/security/provider/SHA5", 8, Element::Wide, Some(128)),
            Digest::Sha3 => ("sun/security/provider/SHA3", 25, Element::Wide, None),
        }
    }

    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots) {
        let (_, _, each, _) = self.shape();
        let block: Vec<u8> = slots.take_row(jvm, Element::Byte).into_iter().map(|b| b as u8).collect();
        slots.leave(2);
        let state = slots.take_row(jvm, each);
        slots.give_row(jvm, each, &self.next(&state, &block));
    }

    fn next(self, state: &[u64], block: &[u8]) -> Vec<u64> {
        fn ints<const N: usize>(words: &[u64]) -> [u32; N] {
            std::array::from_fn(|i| words[i] as u32)
        }
        let wide = |new: &[u32]| new.iter().map(|w| *w as u64).collect();
        match self {
            Digest::Md5 => wide(&md5(ints(state), block)),
            Digest::Sha1 => wide(&sha1(ints(state), block)),
            Digest::Sha256 => wide(&sha256(ints(state), block)),
            Digest::Sha512 => sha512(std::array::from_fn(|i| state[i]), block).to_vec(),
            Digest::Sha3 => sha3(std::array::from_fn(|i| state[i]), block).to_vec(),
        }
    }
}

impl Jvm {
    /// `implCompress0(byte[] buf, int ofs)`: one block into the digest's `state`. The checks are in Java, before it.
    ///
    /// HotSpot reads the block of most with vector loads, 16 bytes each on x86 and ARM, of which neither manual says that they
    /// are one access. So here each byte is one. It never makes the Java code's array `W`.
    pub(crate) fn digest(&mut self, kind: Digest) -> Vec<Ins> {
        let (class, words, each, block) = kind.shape();
        let words = [Const(0), Const(words as i64), Const(0), Ins::Row(Row::Load(each))];
        let block = match block {
            Some(n) => vec![Const(n)],
            None => vec![Local(0), self.get("sun/security/provider/DigestBase", "blockSize", "I")],
        };
        let field = if each == Element::Wide { "[J" } else { "[I" };
        let mut code = Code::new(&[Local(0), self.get(class, "state", field)]);
        code.add(&words).add(&[Local(1), Local(2)]).add(&block).add(&[Const(0), Ins::Row(Row::Load(Element::Byte))]);
        code.add(&[Ins::Digest(kind), Const(0), Ins::Row(Row::Store(each)), Return]).end()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The examples that go with their definitions: of "abc", and for SHA-3 of nothing.
    #[test]
    fn a_block_gives_what_the_definitions_say() {
        let mut block = [0; 128];
        block[..4].copy_from_slice(b"abc\x80");
        block[56] = 24;
        assert_eq!(md5([0x6745_2301, 0xefcd_ab89, 0x98ba_dcfe, 0x1032_5476], &block[..64])[0].to_be(), 0x9001_5098);
        (block[56], block[63]) = (0, 24);
        let start = [0x6745_2301, 0xefcd_ab89, 0x98ba_dcfe, 0x1032_5476, 0xc3d2_e1f0];
        assert_eq!(sha1(start, &block[..64])[..2], [0xa999_3e36, 0x4706_816a]);
        let mut block = [0; 136];
        (block[0], block[135]) = (6, 0x80);
        assert_eq!(sha3([0; 25], &block)[0].to_be(), 0xa7ff_c6f8_bf1e_d766);
    }
}
