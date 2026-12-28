//! Makes DEFLATE (RFC 1951). Many outputs are right for one input, and a program sees which it gets, at least by its
//! length. So this makes the same choices as zlib 1.3 with a window of 32 KB and its default memory, which is how the
//! JDK calls it: how it looks for repetitions at each level, where a block ends, and how that is coded. Written anew, after
//! the algorithms of zlib's deflate.c and trees.c; its licence is in `licenses/zlib.txt`.

use crate::zip::inflate::{adler, extra_of_distance, extra_of_length, ORDER};
use serde::{Deserialize, Serialize};

const HALF: usize = 1 << 15;
const FULL: usize = 2 * HALF;
const LEAST: usize = 3;
const MOST: usize = 258;
/// With less than this ahead it asks for more input first.
const AHEAD: usize = MOST + LEAST + 1;
/// How far back it looks.
const FAR: usize = HALF - AHEAD;
/// A repetition of three bytes from further back than this costs more than the bytes.
const TOO_FAR: usize = 4096;
/// So many literals and repetitions are in a block at most.
const SYMBOLS: usize = (1 << 14) - 1;
/// What zlib has room for that isn't given out yet.
const PENDING: usize = 1 << 16;
/// The end of a block, among the literals.
const END: usize = 256;

/// The flushes that Java has, and the one that a change of level makes.
pub const NONE: u32 = 0;
pub const FULLY: u32 = 3;
pub const FINISH: u32 = 4;
const BLOCK: u32 = 5;

const FILTERED: u32 = 1;
const HUFFMAN_ONLY: u32 = 2;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum How {
    Stored,
    /// Takes the first repetition it finds.
    Fast,
    /// Looks whether the next byte begins a longer one.
    Slow,
}

/// Of each level: from which length on it looks less far, which length is good enough not to look at the next byte (or,
/// if fast, to skip the bytes within), which to stop at, and how many places it looks at.
const LEVELS: [(How, usize, usize, usize, usize); 10] = [
    (How::Stored, 0, 0, 0, 0),
    (How::Fast, 4, 4, 8, 4),
    (How::Fast, 4, 5, 16, 8),
    (How::Fast, 4, 6, 32, 32),
    (How::Slow, 4, 4, 16, 16),
    (How::Slow, 8, 16, 32, 32),
    (How::Slow, 8, 16, 128, 128),
    (How::Slow, 8, 32, 128, 256),
    (How::Slow, 32, 128, 258, 1024),
    (How::Slow, 32, 258, 258, 4096),
];

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Stage {
    Begins,
    Busy,
    Finishing,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Deflate {
    framed: bool,
    level: usize,
    strategy: u32,
    stage: Stage,
    /// The sum at the end has been written.
    closed: bool,
    /// None before the first call; and -1 if it had no room.
    last_flush: Option<i32>,
    pub sum: u32,
    /// Bytes that have no room yet.
    pending: Vec<u8>,
    hold: u64,
    bits: u32,
    window: Vec<u8>,
    /// By the hash of three bytes, where they were last; and for each place the one before with that hash.
    heads: Vec<u16>,
    before: Vec<u16>,
    hash: usize,
    at: usize,
    ahead: usize,
    block: i64,
    /// So many bytes before `at` have no hash yet.
    unhashed: usize,
    length: usize,
    from: usize,
    last_length: usize,
    /// The byte before is not written yet.
    waits: bool,
    /// Since level 0 began, how often the window moved: 2 is more than once. At other levels, the repetitions so far.
    moved: u32,
    /// Distance (0: a literal) and length less 3, or the literal.
    symbols: Vec<(u16, u8)>,
}

/// The rest of the input of a call, and its output.
struct Io<'a> {
    input: &'a [u8],
    out: Vec<u8>,
    room: usize,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum End {
    Fine,
    Finished,
    /// Nothing could be done.
    Nothing,
    /// It mustn't be asked for now.
    Wrong,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Did {
    NeedsMore,
    Block,
    Finishing,
    Finished,
}

pub struct DeflateOutput {
    pub end: End,
    pub took: usize,
    pub out: Vec<u8>,
}

impl Deflate {
    /// Level -1 is 6.
    pub fn new(level: i32, strategy: u32, framed: bool) -> Deflate {
        Deflate {
            framed,
            level: if level < 0 { 6 } else { level as usize },
            strategy,
            stage: Stage::Begins,
            closed: false,
            last_flush: None,
            sum: 1,
            pending: Vec::new(),
            hold: 0,
            bits: 0,
            window: vec![0; FULL],
            heads: vec![0; HALF],
            before: vec![0; HALF],
            hash: 0,
            at: 0,
            ahead: 0,
            block: 0,
            unhashed: 0,
            length: LEAST - 1,
            from: 0,
            last_length: LEAST - 1,
            waits: false,
            moved: 0,
            symbols: Vec::new(),
        }
    }

    pub fn reset(&mut self) {
        *self = Deflate::new(self.level as i32, self.strategy, self.framed);
    }

    pub fn run(&mut self, input: &[u8], room: usize, flush: u32) -> DeflateOutput {
        let mut io = Io { input, out: Vec::new(), room };
        let end = self.deflate(&mut io, flush);
        DeflateOutput { end, took: input.len() - io.input.len(), out: io.out }
    }

    /// Another level or strategy from here on. What came before is written first, and if there isn't room for that,
    /// nothing changes.
    pub fn change(&mut self, input: &[u8], room: usize, level: i32, strategy: u32) -> DeflateOutput {
        let mut io = Io { input, out: Vec::new(), room };
        let level = if level < 0 { 6 } else { level as usize };
        let another = strategy != self.strategy || LEVELS[level].0 != LEVELS[self.level].0;
        let mut end = End::Fine;
        if another && self.last_flush.is_some() {
            if self.deflate(&mut io, BLOCK) == End::Wrong {
                end = End::Wrong;
            } else if !io.input.is_empty() || self.at as i64 - self.block + self.ahead as i64 != 0 {
                end = End::Nothing;
            }
        }
        if end == End::Fine {
            if self.level != level && self.level == 0 {
                // Level 0 doesn't look at the hashes, so they are behind.
                match self.moved {
                    0 => {}
                    1 => self.slide(),
                    _ => self.heads.fill(0),
                }
                self.moved = 0;
            }
            (self.level, self.strategy) = (level, strategy);
        }
        DeflateOutput { end, took: input.len() - io.input.len(), out: io.out }
    }

    /// Whether it can be given now. As in zlib, after the sum at the end it can, and changes nothing that is seen.
    pub fn set_dictionary(&mut self, bytes: &[u8]) -> bool {
        if self.framed && self.stage != Stage::Begins && !self.closed || self.ahead > 0 {
            return false;
        }
        if self.framed && !self.closed {
            self.sum = adler(self.sum, bytes);
        }
        let bytes = if bytes.len() >= HALF {
            if !self.framed {
                self.heads.fill(0);
                (self.at, self.block, self.unhashed) = (0, 0, 0);
            }
            &bytes[bytes.len() - HALF..]
        } else {
            bytes
        };
        let framed = std::mem::take(&mut self.framed);
        let mut io = Io { input: bytes, out: Vec::new(), room: 0 };
        self.fill(&mut io);
        while self.ahead >= LEAST {
            for _ in 0..self.ahead - (LEAST - 1) {
                self.insert();
                self.at += 1;
            }
            self.ahead = LEAST - 1;
            self.fill(&mut io);
        }
        self.at += self.ahead;
        self.block = self.at as i64;
        self.unhashed = self.ahead;
        self.ahead = 0;
        (self.length, self.last_length, self.waits) = (LEAST - 1, LEAST - 1, false);
        self.framed = framed;
        true
    }

    fn deflate(&mut self, io: &mut Io, flush: u32) -> End {
        if self.stage == Stage::Finishing && flush != FINISH {
            return End::Wrong;
        }
        if io.room == 0 {
            return End::Nothing;
        }
        let rank = |f: i32| f * 2 - if f > 4 { 9 } else { 0 };
        let was = self.last_flush.replace(flush as i32).unwrap_or(-2);
        if !self.pending.is_empty() {
            self.give(io);
            if io.room == 0 {
                self.last_flush = Some(-1);
                return End::Fine;
            }
        } else if io.input.is_empty() && rank(flush as i32) <= rank(was) && flush != FINISH {
            return End::Nothing;
        }
        if self.stage == Stage::Finishing && !io.input.is_empty() {
            return End::Nothing;
        }
        if self.stage == Stage::Begins {
            if self.framed {
                let level = match self.level {
                    _ if self.strategy >= HUFFMAN_ONLY => 0,
                    0 | 1 => 0,
                    2..=5 => 1,
                    6 => 2,
                    _ => 3,
                };
                let mut header = 0x7800 | level << 6 | if self.at != 0 { 0x20 } else { 0 };
                header += 31 - header % 31;
                self.pending.extend((header as u16).to_be_bytes());
                if self.at != 0 {
                    self.pending.extend(self.sum.to_be_bytes());
                }
                self.sum = 1;
            }
            self.stage = Stage::Busy;
            self.give(io);
            if !self.pending.is_empty() {
                self.last_flush = Some(-1);
                return End::Fine;
            }
        }
        if !io.input.is_empty() || self.ahead > 0 || flush != NONE && self.stage != Stage::Finishing {
            let did = match LEVELS[self.level].0 {
                How::Stored => self.stored(io, flush),
                _ if self.strategy == HUFFMAN_ONLY => self.literals_only(io, flush),
                How::Fast => self.fast(io, flush),
                How::Slow => self.slow(io, flush),
            };
            if matches!(did, Did::Finishing | Did::Finished) {
                self.stage = Stage::Finishing;
            }
            if matches!(did, Did::NeedsMore | Did::Finishing) {
                if io.room == 0 {
                    self.last_flush = Some(-1);
                }
                return End::Fine;
            }
            if did == Did::Block {
                if flush != BLOCK {
                    self.write_stored(&[], 0, false);
                    if flush == FULLY {
                        // What comes after can be read without what came before.
                        self.heads.fill(0);
                        if self.ahead == 0 {
                            (self.at, self.block, self.unhashed) = (0, 0, 0);
                        }
                    }
                }
                self.give(io);
                if io.room == 0 {
                    self.last_flush = Some(-1);
                    return End::Fine;
                }
            }
        }
        if flush != FINISH {
            return End::Fine;
        }
        if !self.framed || self.closed {
            return End::Finished;
        }
        self.pending.extend(self.sum.to_be_bytes());
        self.give(io);
        self.closed = true;
        if self.pending.is_empty() {
            End::Finished
        } else {
            End::Fine
        }
    }

    // The input and the window.

    fn take(&mut self, io: &mut Io, most: usize) -> Vec<u8> {
        let (some, rest) = io.input.split_at(most.min(io.input.len()));
        io.input = rest;
        if self.framed {
            self.sum = adler(self.sum, some);
        }
        some.to_vec()
    }

    fn slide(&mut self) {
        for n in self.heads.iter_mut().chain(&mut self.before) {
            *n = n.saturating_sub(HALF as u16);
        }
    }

    fn fill(&mut self, io: &mut Io) {
        loop {
            if self.at >= HALF + FAR {
                self.window.copy_within(HALF.., 0);
                self.from = self.from.wrapping_sub(HALF);
                self.at -= HALF;
                self.block -= HALF as i64;
                self.unhashed = self.unhashed.min(self.at);
                self.slide();
            }
            if io.input.is_empty() {
                break;
            }
            let end = self.at + self.ahead;
            let some = self.take(io, FULL - end);
            self.window[end..end + some.len()].copy_from_slice(&some);
            self.ahead += some.len();
            // Those that couldn't be hashed when the input ended.
            if self.ahead + self.unhashed >= LEAST {
                let mut s = self.at - self.unhashed;
                self.hash = self.window[s] as usize;
                self.update(s + 1);
                while self.unhashed > 0 {
                    self.update(s + 2);
                    self.before[s % HALF] = self.heads[self.hash];
                    self.heads[self.hash] = s as u16;
                    s += 1;
                    self.unhashed -= 1;
                    if self.ahead + self.unhashed < LEAST {
                        break;
                    }
                }
            }
            if self.ahead >= AHEAD || io.input.is_empty() {
                break;
            }
        }
    }

    fn update(&mut self, at: usize) {
        self.hash = (self.hash << 5 ^ self.window[at] as usize) % HALF;
    }

    /// The three bytes here are known from now on. Answers where they were last.
    fn insert(&mut self) -> usize {
        self.update(self.at + 2);
        let head = self.heads[self.hash];
        self.before[self.at % HALF] = head;
        self.heads[self.hash] = self.at as u16;
        head as usize
    }

    /// The longest repetition of what is here, longer than the last, among the places with this hash.
    fn longest(&mut self, mut place: usize) -> usize {
        let (_, good, _, nice, mut places) = LEVELS[self.level];
        if self.last_length >= good {
            places >>= 2;
        }
        let nice = nice.min(self.ahead);
        let limit = self.at.saturating_sub(FAR);
        let mut best = self.last_length;
        let (known, at) = (&self.window, self.at);
        let here = &known[at..at + MOST];
        loop {
            // After a change of level `best` can be 0, and zlib then compares the bytes before.
            if known[place + best] == known[at + best] && known[place + best - 1] == known[at + best - 1] {
                let same = here.iter().zip(&known[place..]).take_while(|(a, b)| a == b).count();
                if same > best && same >= LEAST {
                    self.from = place;
                    best = same;
                    if best >= nice {
                        break;
                    }
                }
            }
            place = self.before[place % HALF] as usize;
            places -= 1;
            if place <= limit || places == 0 {
                break;
            }
        }
        best.min(self.ahead)
    }

    // The ways to look for repetitions.

    /// Adds a literal, or a repetition. Is the block full?
    fn tally(&mut self, distance: usize, length: usize) -> bool {
        self.symbols.push((distance as u16, length as u8));
        if distance > 0 {
            self.moved += 1;
        }
        self.symbols.len() == SYMBOLS
    }

    fn end_block(&mut self, io: &mut Io, last: bool) {
        self.write_block(last);
        self.block = self.at as i64;
        self.give(io);
    }

    /// Is there enough to look at? If not: whether that is all there is, or how it ends.
    fn looks(&mut self, io: &mut Io, flush: u32) -> Option<Option<Did>> {
        if self.ahead < AHEAD {
            self.fill(io);
            if self.ahead < AHEAD && flush == NONE {
                return Some(Some(Did::NeedsMore));
            }
            if self.ahead == 0 {
                return Some(None);
            }
        }
        None
    }

    fn at_the_end(&mut self, io: &mut Io, flush: u32) -> Did {
        if flush == FINISH {
            self.end_block(io, true);
            return if io.room == 0 { Did::Finishing } else { Did::Finished };
        }
        if !self.symbols.is_empty() {
            self.end_block(io, false);
            if io.room == 0 {
                return Did::NeedsMore;
            }
        }
        Did::Block
    }

    fn fast(&mut self, io: &mut Io, flush: u32) -> Did {
        loop {
            match self.looks(io, flush) {
                Some(Some(did)) => return did,
                Some(None) => break,
                None => {}
            }
            let place = if self.ahead >= LEAST { self.insert() } else { 0 };
            if place != 0 && self.at - place <= FAR {
                self.length = self.longest(place);
            }
            let full = if self.length >= LEAST {
                let full = self.tally(self.at - self.from, self.length - LEAST);
                self.ahead -= self.length;
                if self.length <= LEVELS[self.level].2 && self.ahead >= LEAST {
                    for _ in 1..self.length {
                        self.at += 1;
                        self.insert();
                    }
                    self.at += 1;
                } else {
                    self.at += self.length;
                    self.hash = self.window[self.at] as usize;
                    self.update(self.at + 1);
                }
                self.length = 0;
                full
            } else {
                let full = self.tally(0, self.window[self.at] as usize);
                self.ahead -= 1;
                self.at += 1;
                full
            };
            if full {
                self.end_block(io, false);
                if io.room == 0 {
                    return Did::NeedsMore;
                }
            }
        }
        self.unhashed = self.at.min(LEAST - 1);
        self.at_the_end(io, flush)
    }

    fn slow(&mut self, io: &mut Io, flush: u32) -> Did {
        loop {
            match self.looks(io, flush) {
                Some(Some(did)) => return did,
                Some(None) => break,
                None => {}
            }
            let place = if self.ahead >= LEAST { self.insert() } else { 0 };
            self.last_length = self.length;
            let last_from = self.from;
            self.length = LEAST - 1;
            if place != 0 && self.last_length < LEVELS[self.level].2 && self.at - place <= FAR {
                self.length = self.longest(place);
                let short = self.length == LEAST && self.at.wrapping_sub(self.from) > TOO_FAR;
                if self.length <= 5 && (self.strategy == FILTERED || short) {
                    self.length = LEAST - 1;
                }
            }
            if self.last_length >= LEAST && self.length <= self.last_length {
                // The one at the byte before is as good.
                let hashed = self.at + self.ahead - LEAST;
                let full = self.tally((self.at - 1).wrapping_sub(last_from), self.last_length - LEAST);
                self.ahead -= self.last_length - 1;
                for _ in 0..self.last_length - 2 {
                    self.at += 1;
                    if self.at <= hashed {
                        self.insert();
                    }
                }
                self.last_length = 0;
                self.waits = false;
                self.length = LEAST - 1;
                self.at += 1;
                if full {
                    self.end_block(io, false);
                    if io.room == 0 {
                        return Did::NeedsMore;
                    }
                }
            } else if self.waits {
                if self.tally(0, self.window[self.at - 1] as usize) {
                    self.end_block(io, false);
                }
                self.at += 1;
                self.ahead -= 1;
                if io.room == 0 {
                    return Did::NeedsMore;
                }
            } else {
                self.waits = true;
                self.at += 1;
                self.ahead -= 1;
            }
        }
        if std::mem::take(&mut self.waits) {
            self.tally(0, self.window[self.at - 1] as usize);
        }
        self.unhashed = self.at.min(LEAST - 1);
        self.at_the_end(io, flush)
    }

    fn literals_only(&mut self, io: &mut Io, flush: u32) -> Did {
        loop {
            if self.ahead == 0 {
                self.fill(io);
                if self.ahead == 0 {
                    if flush == NONE {
                        return Did::NeedsMore;
                    }
                    break;
                }
            }
            self.length = 0;
            let full = self.tally(0, self.window[self.at] as usize);
            self.ahead -= 1;
            self.at += 1;
            if full {
                self.end_block(io, false);
                if io.room == 0 {
                    return Did::NeedsMore;
                }
            }
        }
        self.unhashed = 0;
        self.at_the_end(io, flush)
    }

    /// Level 0. Straight from the input to the output if it can be; the window keeps what doesn't fit, and what a later
    /// level may refer to.
    fn stored(&mut self, io: &mut Io, flush: u32) -> Did {
        let header = |bits: u32| (bits as usize + 42) >> 3;
        let least = (PENDING - 5).min(HALF);
        let input = io.input;
        let mut last = false;
        while !last {
            let head = header(self.bits);
            if io.room < head {
                break;
            }
            let left = (self.at as i64 - self.block) as usize;
            let all = left + io.input.len();
            let n = all.min(0xffff).min(io.room - head);
            if n < least && (n == 0 && flush != FINISH || flush == NONE || n != all) {
                break;
            }
            last = flush == FINISH && n == all;
            self.write_stored(&[], n, last);
            self.give(io);
            let kept = left.min(n);
            let block = self.block as usize;
            io.out.extend(&self.window[block..block + kept]);
            self.block += kept as i64;
            let some = self.take(io, n - kept);
            io.out.extend(&some);
            io.room -= n;
        }
        let used = &input[..input.len() - io.input.len()];
        if !used.is_empty() {
            if used.len() >= HALF {
                self.moved = 2;
                self.window[..HALF].copy_from_slice(&used[used.len() - HALF..]);
                self.at = HALF;
                self.unhashed = HALF;
            } else {
                if FULL - self.at <= used.len() {
                    self.at -= HALF;
                    self.window.copy_within(HALF..HALF + self.at, 0);
                    self.moved = (self.moved + 1).min(2);
                    self.unhashed = self.unhashed.min(self.at);
                }
                self.window[self.at..self.at + used.len()].copy_from_slice(used);
                self.at += used.len();
                self.unhashed += used.len().min(HALF - self.unhashed);
            }
            self.block = self.at as i64;
        }
        if last {
            return Did::Finished;
        }
        if flush != NONE && flush != FINISH && io.input.is_empty() && self.at as i64 == self.block {
            return Did::Block;
        }
        let mut have = FULL - self.at;
        if io.input.len() > have && self.block >= HALF as i64 {
            self.block -= HALF as i64;
            self.at -= HALF;
            self.window.copy_within(HALF..HALF + self.at, 0);
            self.moved = (self.moved + 1).min(2);
            have += HALF;
            self.unhashed = self.unhashed.min(self.at);
        }
        let some = self.take(io, have);
        self.window[self.at..self.at + some.len()].copy_from_slice(&some);
        self.at += some.len();
        self.unhashed += some.len().min(HALF - self.unhashed);
        let have = (PENDING - header(self.bits)).min(0xffff);
        let left = (self.at as i64 - self.block) as usize;
        let all = (left > 0 || flush == FINISH) && flush != NONE && io.input.is_empty() && left <= have;
        if left >= have.min(HALF) || all {
            let n = left.min(have);
            last = flush == FINISH && io.input.is_empty() && n == left;
            let block = self.block as usize;
            let bytes = self.window[block..block + n].to_vec();
            self.write_stored(&bytes, n, last);
            self.block += n as i64;
            self.give(io);
        }
        if last {
            Did::Finishing
        } else {
            Did::NeedsMore
        }
    }

    // What is written.

    fn send(&mut self, value: u32, bits: u32) {
        self.hold |= (value as u64) << self.bits;
        self.bits += bits;
        while self.bits >= 16 {
            self.pending.extend((self.hold as u16).to_le_bytes());
            self.hold >>= 16;
            self.bits -= 16;
        }
    }

    /// Up to the end of a byte.
    fn align(&mut self) {
        while self.bits > 0 {
            self.pending.push(self.hold as u8);
            self.hold >>= 8;
            self.bits = self.bits.saturating_sub(8);
        }
        self.hold = 0;
    }

    /// As much as there is room for.
    fn give(&mut self, io: &mut Io) {
        if self.bits >= 8 {
            self.pending.push(self.hold as u8);
            self.hold >>= 8;
            self.bits -= 8;
        }
        let n = self.pending.len().min(io.room);
        io.out.extend(self.pending.drain(..n));
        io.room -= n;
    }

    /// These bytes, or the head for so many.
    fn write_stored(&mut self, bytes: &[u8], count: usize, last: bool) {
        self.send(last as u32, 3);
        self.align();
        self.pending.extend((count as u16).to_le_bytes());
        self.pending.extend((!(count as u16)).to_le_bytes());
        self.pending.extend(bytes);
    }

    /// Everything since the last block, in whichever of the three ways is shortest.
    fn write_block(&mut self, last: bool) {
        let symbols = std::mem::take(&mut self.symbols);
        self.moved = 0;
        let mut counts = [vec![0u32; 286], vec![0u32; 30]];
        counts[0][END] = 1;
        for &(distance, length) in &symbols {
            if distance == 0 {
                counts[0][length as usize] += 1;
            } else {
                counts[0][END + 1 + code_of_length(length)] += 1;
                counts[1][code_of_distance(distance as usize - 1)] += 1;
            }
        }
        let fixed_lengths: Vec<u8> = (0..288).map(fixed_length).collect();
        let fixed = [&fixed_lengths[..286], &[5; 30][..]];
        let extras: [&dyn Fn(usize) -> u32; 2] =
            [&|s| if s > END { extra_of_length(s - END - 1) } else { 0 }, &extra_of_distance];
        let (mut own_bits, mut fixed_bits) = (0i64, 0i64);
        let [literals, distances] = [0, 1].map(|i| {
            let (t, own, fix) = tree(&counts[i], extras[i], 15, Some(fixed[i]));
            own_bits += own;
            fixed_bits += fix;
            t
        });
        let runs: Vec<(u8, u8)> = [&literals, &distances].iter().flat_map(|t| runs(t)).collect();
        let mut of_runs = vec![0; 19];
        runs.iter().for_each(|r| of_runs[r.0 as usize] += 1);
        let extra = |s: usize| [2, 3, 7].get(s.wrapping_sub(16)).copied().unwrap_or(0);
        let (lengths, bits, _) = tree(&of_runs, &extra, 7, None);
        let lengths = {
            let mut l = lengths;
            l.resize(19, 0);
            l
        };
        let used = (3..19).rev().find(|i| lengths[ORDER[*i]] != 0).unwrap_or(2) + 1;
        own_bits += bits + 3 * used as i64 + 14;
        let bytes_of = |bits: i64| (bits + 3 + 7) >> 3;
        let fixed_bytes = bytes_of(fixed_bits);
        let least = bytes_of(own_bits).min(fixed_bytes);
        let stored = self.at as i64 - self.block;
        if stored + 4 <= least && self.block >= 0 {
            let bytes = self.window[self.block as usize..self.at].to_vec();
            self.write_stored(&bytes, bytes.len(), last);
        } else if fixed_bytes == least {
            self.send(1 << 1 | last as u32, 3);
            self.write_symbols(&symbols, &fixed_lengths, &[5; 30]);
        } else {
            self.send(2 << 1 | last as u32, 3);
            self.send(literals.len() as u32 - 257, 5);
            self.send(distances.len() as u32 - 1, 5);
            self.send(used as u32 - 4, 4);
            ORDER[..used].iter().for_each(|i| self.send(lengths[*i] as u32, 3));
            let codes = codes(&lengths);
            for (s, more) in runs {
                self.send(codes[s as usize], lengths[s as usize] as u32);
                self.send(more as u32, extra(s as usize));
            }
            self.write_symbols(&symbols, &literals, &distances);
        }
        if last {
            self.align();
        }
    }

    fn write_symbols(&mut self, symbols: &[(u16, u8)], literals: &[u8], distances: &[u8]) {
        let (l, d) = (codes(literals), codes(distances));
        for &(distance, length) in symbols {
            if distance == 0 {
                self.send(l[length as usize], literals[length as usize] as u32);
                continue;
            }
            let code = code_of_length(length);
            self.send(l[END + 1 + code], literals[END + 1 + code] as u32);
            self.send(
                length as u32
                    - first_of(code, 28, &extra_of_length) * (code != 28) as u32
                    - if code == 28 { 255 } else { 0 },
                extra_of_length(code),
            );
            let far = distance as usize - 1;
            let code = code_of_distance(far);
            self.send(d[code], distances[code] as u32);
            self.send(far as u32 - first_of(code, 30, &extra_of_distance), extra_of_distance(code));
        }
        self.send(l[END], literals[END] as u32);
    }
}

fn fixed_length(symbol: usize) -> u8 {
    match symbol {
        0..=143 | 280.. => 8,
        144..=255 => 9,
        _ => 7,
    }
}

/// Where the numbers of this code begin.
fn first_of(code: usize, all: usize, extra: &dyn Fn(usize) -> u32) -> u32 {
    (0..code.min(all)).map(|c| 1 << extra(c)).sum()
}

/// Of a length less 3.
fn code_of_length(length: u8) -> usize {
    match length as usize {
        255 => 28,
        n @ 0..=7 => n,
        n => {
            let extra = n.ilog2() as usize - 2;
            extra * 4 + (n >> extra)
        }
    }
}

/// Of a distance less 1.
fn code_of_distance(far: usize) -> usize {
    match far {
        0..=3 => far,
        n => {
            let extra = n.ilog2() as usize - 1;
            extra * 2 + (n >> extra)
        }
    }
}

/// The bits of each symbol, as they are sent: the first is the lowest.
fn codes(lengths: &[u8]) -> Vec<u32> {
    let mut counts = [0u32; 17];
    lengths.iter().filter(|l| **l > 0).for_each(|l| counts[*l as usize] += 1);
    let mut next = [0u32; 17];
    for n in 1..16 {
        next[n] = (next[n - 1] + counts[n - 1]) << 1;
    }
    let code = |l: &u8| {
        if *l == 0 {
            return 0;
        }
        next[*l as usize] += 1;
        (next[*l as usize] - 1).reverse_bits() >> (32 - *l as u32)
    };
    lengths.iter().map(code).collect()
}

/// The lengths of a Huffman code with at least two symbols, up to the last that is used; how many bits everything takes
/// in it, and in the fixed one. Which of several best codes it is depends on the order of the heap, so that is zlib's.
fn tree(counts: &[u32], extra: &dyn Fn(usize) -> u32, longest: usize, fixed: Option<&[u8]>) -> (Vec<u8>, i64, i64) {
    let all = counts.len();
    let mut freq = counts.to_vec();
    freq.resize(2 * all + 1, 0);
    let mut depth = vec![0u8; 2 * all + 1];
    let mut parent = vec![0usize; 2 * all + 1];
    let mut heap: Vec<usize> = (0..all).filter(|n| freq[*n] > 0).collect();
    let mut last = heap.last().map_or(-1, |n| *n as i64);
    let (mut own, mut others) = (0i64, 0i64);
    while heap.len() < 2 {
        let n = if last < 2 {
            last += 1;
            last as usize
        } else {
            0
        };
        heap.push(n);
        freq[n] = 1;
        // It is no part of the data: what it adds below is taken off here.
        own -= 1;
        others -= fixed.map_or(0, |f| f[n] as i64);
    }
    let last = last as usize;
    let before = |freq: &[u32], depth: &[u8], a: usize, b: usize| (freq[a], depth[a]) <= (freq[b], depth[b]);
    // Counted from 1, as heaps are easiest.
    let sink = |heap: &mut [usize], freq: &[u32], depth: &[u8], mut k: usize| {
        let v = heap[k - 1];
        let mut j = 2 * k;
        while j <= heap.len() {
            if j < heap.len() && before(freq, depth, heap[j], heap[j - 1]) {
                j += 1;
            }
            if before(freq, depth, v, heap[j - 1]) {
                break;
            }
            heap[k - 1] = heap[j - 1];
            k = j;
            j *= 2;
        }
        heap[k - 1] = v;
    };
    for k in (1..=heap.len() / 2).rev() {
        sink(&mut heap, &freq, &depth, k);
    }
    let mut sorted = Vec::new();
    let mut node = all;
    while heap.len() > 1 {
        let n = heap.swap_remove(0);
        sink(&mut heap, &freq, &depth, 1);
        let m = heap[0];
        sorted.extend([n, m]);
        freq[node] = freq[n] + freq[m];
        depth[node] = depth[n].max(depth[m]) + 1;
        (parent[n], parent[m]) = (node, node);
        heap[0] = node;
        node += 1;
        sink(&mut heap, &freq, &depth, 1);
    }
    let root = heap[0];
    let mut lengths = vec![0usize; 2 * all + 1];
    let mut of_length = vec![0i64; longest + 1];
    let mut over = 0i64;
    for n in sorted.iter().rev().copied() {
        debug_assert_ne!(n, root);
        let mut bits = lengths[parent[n]] + 1;
        if bits > longest {
            bits = longest;
            over += 1;
        }
        lengths[n] = bits;
        if n <= last {
            of_length[bits] += 1;
            own += freq[n] as i64 * (bits as i64 + extra(n) as i64);
            others += fixed.map_or(0, |f| freq[n] as i64 * (f[n] as i64 + extra(n) as i64));
        }
    }
    if over > 0 {
        while over > 0 {
            let bits = (1..longest).rev().find(|b| of_length[*b] > 0).expect("a shorter one");
            of_length[bits] -= 1;
            of_length[bits + 1] += 2;
            of_length[longest] -= 1;
            over -= 2;
        }
        let mut leaves = sorted.iter().copied().filter(|n| *n <= last);
        for bits in (1..=longest).rev() {
            for _ in 0..of_length[bits] {
                let n = leaves.next().expect("one for each");
                own += (bits as i64 - lengths[n] as i64) * freq[n] as i64;
                lengths[n] = bits;
            }
        }
    }
    (lengths[..=last].iter().map(|l| *l as u8).collect(), own, others)
}

/// A code's lengths as they are sent: a length itself, or that it is repeated, and how often beyond the least.
fn runs(lengths: &[u8]) -> Vec<(u8, u8)> {
    let mut all = Vec::new();
    let mut last = None;
    let mut at = 0;
    while at < lengths.len() {
        let this = lengths[at];
        let (most, least) = match this {
            0 => (138, 3),
            _ if last == Some(this) => (6, 3),
            _ => (7, 4),
        };
        let n = lengths[at..].iter().take(most).take_while(|l| **l == this).count();
        at += n;
        if n < least {
            all.extend(vec![(this, 0); n]);
        } else if this != 0 {
            let mut n = n;
            if last != Some(this) {
                all.push((this, 0));
                n -= 1;
            }
            all.push((16, n as u8 - 3));
        } else if n <= 10 {
            all.push((17, n as u8 - 3));
        } else {
            all.push((18, n as u8 - 11));
        }
        last = Some(this);
    }
    all
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::zip::inflate::{crc, Inflate};

    /// Repetitions from near and far, with other bytes among them.
    fn data() -> Vec<u8> {
        let (mut b, mut s) = (Vec::new(), 1u32);
        for i in 0..150_000usize {
            s = s.wrapping_mul(1_103_515_245).wrapping_add(12345);
            let r = (s >> 16) as usize;
            let back = if r.is_multiple_of(3) { 40 } else { (i >> 12) * 7 };
            b.push(if i > 300 && !r.is_multiple_of(16) { b[i - 1 - back] } else { (r >> 4) as u8 });
        }
        b
    }

    /// What the JDK 21's Deflater made of the same calls with zlib 1.3: from this level to that after a flush, by this
    /// strategy, so many bytes and their CRC-32.
    const MADE: [(i32, i32, u32, usize, u32); 17] = [
        (0, 0, 0, 150025, 0xd98479a9),
        (1, 1, 0, 68861, 0x4220b007),
        (2, 2, 0, 67156, 0xefd67ff8),
        (3, 3, 0, 65912, 0x741d283c),
        (4, 4, 0, 61138, 0x6b094295),
        (5, 5, 0, 60891, 0xeaca8ce2),
        (6, 6, 0, 60894, 0xf8b20909),
        (7, 7, 0, 60896, 0x6140c777),
        (8, 8, 0, 60896, 0x6140c777),
        (9, 9, 0, 60896, 0x6140c777),
        (6, 6, 1, 80665, 0x083d20c5),
        (6, 6, 2, 137517, 0x2e53db9b),
        (9, 1, 0, 65469, 0x77b7deac),
        (1, 9, 0, 64294, 0xa6faf8e4),
        (0, 6, 0, 102965, 0x006b0567),
        (6, 0, 0, 107961, 0x2f3909ad),
        (3, 4, 0, 63177, 0xb7956843),
    ];

    #[test]
    fn each_level_and_a_change_of_it_make_the_bytes_that_zlib_makes() {
        const SYNC: u32 = 2;
        let data = data();
        let (first, second) = data.split_at(70_001);
        for (from, to, strategy, size, sum) in MADE {
            let (mut d, mut out) = (Deflate::new(from, 0, false), Vec::new());
            if strategy != 0 {
                d.change(first, 1000, from, strategy);
            }
            let mut left = first;
            loop {
                let made = d.run(left, 1000, SYNC);
                left = &left[made.took..];
                if made.out.is_empty() && left.is_empty() {
                    break;
                }
                out.extend(made.out);
            }
            // zlib takes what it is given with a change at the level before: so that is one byte.
            let (mut left, mut changes) = (&second[..1], from != to);
            while !left.is_empty() {
                let made = if changes { d.change(left, 1000, to, strategy) } else { d.run(left, 1000, NONE) };
                changes &= made.end == End::Nothing;
                left = &left[made.took..];
                out.extend(made.out);
            }
            let mut left = &second[1..];
            loop {
                let made = if changes { d.change(left, 1000, to, strategy) } else { d.run(left, 1000, FINISH) };
                changes &= made.end == End::Nothing;
                left = &left[made.took..];
                out.extend(made.out);
                if made.end == End::Finished {
                    break;
                }
            }
            assert_eq!((out.len(), crc(0, &out)), (size, sum), "from level {from} to {to}, strategy {strategy}");
            let (mut i, mut back) = (Inflate::new(false), Vec::new());
            assert_eq!(i.run(&out, &mut back, data.len()), (crate::zip::inflate::End::Finished, out.len()));
            assert!(back == data);
        }
    }

    /// zlib then looks at the bytes before those it compares. Here that was a subtraction below zero.
    #[test]
    fn a_dictionary_is_taken_before_the_first_byte_and_after_the_last_but_not_between() {
        let mut d = Deflate::new(6, 0, true);
        assert!(d.set_dictionary(b"known"));
        d.run(b"some", 100, NONE);
        assert!(!d.set_dictionary(b"known"));
        d.run(b"", 100, FINISH);
        let sum = d.sum;
        assert!(d.set_dictionary(b"known"));
        assert_eq!(d.sum, sum);
    }

    #[test]
    fn a_faster_level_after_a_block_that_ends_in_a_repetition_makes_the_bytes_that_zlib_makes() {
        let mut d = Deflate::new(6, 0, false);
        let text = b"shells and shells";
        let mut out = d.run(text, 100, 2).out;
        assert_eq!(d.last_length, 0);
        assert_eq!(d.change(&[], 100, 1, 0).end, End::Fine);
        out.extend(d.run(text, 100, FINISH).out);
        let mut back = Vec::new();
        Inflate::new(false).run(&out, &mut back, 100);
        assert_eq!(back, [&text[..], text].concat());
        assert_eq!(
            out,
            [42, 206, 72, 205, 201, 41, 86, 72, 204, 75, 81, 40, 6, 51, 1, 0, 0, 0, 255, 255, 43, 70, 23, 0, 0]
        );
    }
}
