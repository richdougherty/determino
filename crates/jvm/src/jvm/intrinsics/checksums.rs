//! Sums over bytes that Java's classes for them leave to HotSpot's own code: CRC-32, CRC-32C and Adler-32. Each load is a step.
//! One instruction does them all, and comes again until nothing is left: a program that sums takes one step for each load.

use crate::guest::{Answer, Bytes, Request, Stop};
use crate::jvm::intrinsics::{Intrinsic, Way};
use crate::jvm::native::files::Code;
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, Ins, Jvm, Trouble, Ty, Width};
use crate::memory::Order;
use crate::zip::inflate::{adler, crc};
use serde::{Deserialize, Serialize};
use Ins::*;

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Kind {
    Crc32,
    /// The JDK's class turns all its bits at the start and at the end. This doesn't.
    Crc32c,
    Adler32,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Sum {
    /// Gives how many bytes a load of this intrinsic takes at most, as it is set now; 0: all are taken in one step.
    Reads(Intrinsic),
    /// Takes [`State`], and gives the sum.
    Take(Kind),
    /// Of a sum and a number with so many of the next bytes: the next sum. Only made by [`Sum::Take`].
    Next(Kind, u8),
    /// Of the sums of three pieces of so many bytes, one behind the other: that of all. Only made by [`Sum::Take`].
    Join(u16),
}

/// Its operands: the sum, that of the second and of the third piece, and these. The array is 0 where the index is an address. `done`: how much of what is taken together was loaded.
enum State {
    Array = 3,
    Index,
    Left,
    Done,
    Reads,
}

const OPERANDS: usize = 8;

/// So long are the pieces of which HotSpot takes three at once for CRC-32C on x86. Other processors may take loads in any
/// order anyway.
const PIECES: [u16; 3] = [2048, 592, 72];

/// Where the next load is, and to which piece it belongs.
struct Next {
    piece: usize,
    offset: i64,
    /// Up to there the bytes are taken one after the other.
    room: i64,
    /// Three pieces of so many bytes, or all in one.
    pieces: Option<u16>,
}

impl Kind {
    fn next(self, left: i64, done: i64) -> Next {
        let pieces = PIECES.into_iter().find(|p| self == Kind::Crc32c && left >= 3 * *p as i64);
        let Some(size) = pieces else { return Next { piece: 0, offset: done, room: left - done, pieces } };
        // Four bytes of each in turn.
        let (piece, within) = (done % 12 / 4, done % 4);
        Next { piece: piece as usize, offset: piece * size as i64 + done / 12 * 4 + within, room: 4 - within, pieces }
    }

    fn sum(self, sum: i64, bytes: &[u8]) -> i64 {
        let sum = sum as u32;
        let new = match self {
            Kind::Crc32 => crc(sum, bytes),
            Kind::Crc32c => crc32c(sum, bytes.iter().copied()),
            Kind::Adler32 => adler(sum, bytes),
        };
        new as i32 as i64
    }
}

/// CRC-32C (RFC 3720), without turning the bits.
fn crc32c(sum: u32, bytes: impl Iterator<Item = u8>) -> u32 {
    const TABLE: [u32; 256] = crate::zip::inflate::crc_table(0x82f6_3b78);
    bytes.fold(sum, |c, b| TABLE[((c ^ b as u32) & 0xff) as usize] ^ c >> 8)
}

impl Sum {
    /// What it asks for: the next load, or all bytes at once.
    pub(crate) fn request(self, jvm: &Jvm, slots: &Slots) -> Result<Request, Trouble> {
        let Sum::Take(kind) = self else { return Ok(Request::Own) };
        let from = slots.len() - OPERANDS;
        let of = |s: State| slots[from + s as usize];
        let (array, index, left) = (of(State::Array), of(State::Index), of(State::Left));
        if left <= 0 {
            return Ok(Request::Own);
        }
        if of(State::Reads) == 0 {
            return Ok(Request::Peek(Bytes::At { from: jvm.bytes_at(array, index, left)?, count: left as u32 }));
        }
        let next = kind.next(left, of(State::Done));
        let at = jvm.marked_if_native(jvm.bytes_at(array, index + next.offset, 1)?, 1);
        let size = match of(State::Reads) {
            n if n <= next.room && at.is_multiple_of(n as u64) => n as u8,
            _ => 1,
        };
        let known = |s: State| slots.known_at(from + s as usize);
        let address = known(State::Array).and(known(State::Index));
        Ok(Request::Load { at, size, order: Order::Plain, base: array, leads: false, address })
    }

    /// Whether it is through. `asked`: what it asked for before this.
    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots, asked: Request, answer: Answer) -> Result<bool, Trouble> {
        let kind = match self {
            Sum::Reads(i) => {
                slots.push(match (jvm.way_of(i), i) {
                    (Way::Whole, _) => 0,
                    (Way::Word, Intrinsic::Crc32c) => 4,
                    (Way::Word, _) => {
                        if jvm.width == Width::Bits32 {
                            4
                        } else {
                            8
                        }
                    }
                    // Without Java code it is zlib's that runs then, which loads the same.
                    (Way::Element | Way::Vector | Way::Compiled | Way::Java, _) => 1,
                });
                return Ok(true);
            }
            Sum::Take(kind) => kind,
            Sum::Next(..) | Sum::Join(_) => unreachable!("it stands in no code"),
        };
        let from = slots.len() - OPERANDS;
        let place = |s: State| from + s as usize;
        let size = match asked {
            Request::Load { size, .. } => size,
            Request::Peek(_) => {
                let Answer::Bytes(b) = answer else {
                    return Err(Trouble::Stop(Stop("a sum without bytes".into())));
                };
                let sum = kind.sum(slots.take(from), &b);
                slots.set(from, sum);
                slots.truncate(from + 1);
                return Ok(true);
            }
            _ => {
                slots.truncate(from + 1);
                return Ok(true);
            }
        };
        let (left, done) = (slots[place(State::Left)], slots[place(State::Done)]);
        let next = kind.next(left, done);
        slots.promised(match size {
            1 => Element::Byte,
            4 => Element::Int,
            _ => Element::Wide,
        });
        // The sum takes the bytes from the lowest on.
        slots.push(jvm.byte_order().as_little(answer.word()?, size));
        let loaded = (slots[from + OPERANDS], slots.known(0));
        slots.leave(1);
        slots.makes(Ins::Sum(Sum::Next(kind, size)), &[from + next.piece], Some(loaded));
        let mut done = done + size as i64;
        let all = next.pieces.map_or(left, |p| 3 * p as i64);
        let is_through = done == left;
        if done == all {
            if let Some(size) = next.pieces {
                slots.makes(Ins::Sum(Sum::Join(size)), &[from, from + 1, from + 2], None);
                // Those begin anew, from nothing that was loaded.
                slots.end();
                (1..3).for_each(|i| slots.set(from + i, 0));
            }
            // Where it goes on is made from where it began, and not from what was loaded.
            for (s, by) in [(State::Index, all), (State::Left, -all)] {
                let i = place(s);
                slots.end();
                let v = slots.take(i);
                slots.set(i, v + by);
            }
            done = 0;
        }
        slots.end();
        slots.set(place(State::Done), done);
        if is_through {
            slots.truncate(from + 1);
        }
        Ok(is_through)
    }

    /// Those that only calculate.
    pub(crate) fn calculated(self, of: &[i64]) -> i64 {
        match self {
            Sum::Next(kind, size) => kind.sum(of[0], &of[1].to_le_bytes()[..size as usize]),
            Sum::Join(size) => {
                // As many zeros behind each as there are bytes after it.
                let moved = |sum: i64, n: usize| crc32c(sum as u32, std::iter::repeat_n(0, n * size as usize));
                (moved(of[0], 2) ^ moved(of[1], 1) ^ of[2] as u32) as i32 as i64
            }
            Sum::Reads(_) | Sum::Take(_) => unreachable!("it isn't left for later"),
        }
    }

    /// How many of its operands, from the top, have to be known: all but the sums.
    pub(crate) fn needs(self) -> usize {
        if let Sum::Take(_) = self {
            OPERANDS - State::Array as usize
        } else {
            0
        }
    }
}

impl Jvm {
    /// The method has a sum, an array and an index, or an address and an index, and then how many or where it ends.
    pub(crate) fn sum(&mut self, kind: Kind, intrinsic: Intrinsic, method: &str) -> Vec<Ins> {
        let mut code = Code::new(&[Local(0), Const(0), Const(0)]);
        let last = if method.contains("[B") {
            code.add(&[Local(1), Local(2)]);
            3
        } else {
            code.add(&[Const(0), LocalWide(1), Local(3), Const(0), Do(Ty::Long, self::Do::Add), Pop(1)]);
            4
        };
        code.add(&[Local(last)]);
        if kind == Kind::Crc32c {
            code.add(&[Local(last - 1), Do(Ty::Int, self::Do::Sub)]);
        }
        code.add(&[Const(0), Ins::Sum(Sum::Reads(intrinsic)), Ins::Sum(Sum::Take(kind)), ReturnValue]).end()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_byte_is_taken_once_and_pieces_together_give_the_sum_of_all() {
        for kind in [Kind::Crc32, Kind::Crc32c, Kind::Adler32] {
            for len in [0, 1, 215, 216, 217, 1775, 1776, 6143, 6144, 6144 + 1776 + 2 * 216 + 5] {
                let bytes: Vec<u8> = (0..len).map(|i| (i * i / 7 + i) as u8).collect();
                let (mut sums, mut at, mut left, mut seen) = ([1, 0, 0], 0, len, vec![0; len as usize]);
                while left > 0 {
                    let pieces = kind.next(left, 0).pieces;
                    let all = pieces.map_or(left, |p| 3 * p as i64);
                    for done in 0..all {
                        let n = kind.next(left, done);
                        let i = (at + n.offset) as usize;
                        sums[n.piece] = kind.sum(sums[n.piece], &bytes[i..=i]);
                        seen[i] += 1;
                    }
                    if let Some(p) = pieces {
                        sums = [Sum::Join(p).calculated(&sums), 0, 0];
                    }
                    (at, left) = (at + all, left - all);
                }
                assert!(seen.iter().all(|n| *n == 1));
                assert_eq!(sums[0], kind.sum(1, &bytes), "{kind:?} of {len}");
            }
        }
        // The check values that go with their definitions.
        assert_eq!(Kind::Crc32.sum(0, b"123456789") as u32, 0xcbf4_3926);
        assert_eq!(!Kind::Crc32c.sum(-1, b"123456789") as u32, 0xe306_9283);
        assert_eq!(Kind::Adler32.sum(1, b"123456789") as u32, 0x091e_01de);
    }
}
