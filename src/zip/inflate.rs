//! Undoes DEFLATE (RFC 1951), with zlib's frame around it (RFC 1950) or without. It can stop at any byte of the input or
//! of the output and go on later, and has then taken as much as zlib would have: Java programs see that.
//!
//! What it does follows the RFCs. How much it takes, in which order it checks, and its words for what is wrong follow
//! zlib 1.3, whose licence is in `licenses/zlib.txt`.

use serde::{Deserialize, Serialize};

/// How far back a repetition can reach.
const WINDOW: usize = 1 << 15;
const LENGTHS: [u16; 29] =
    [3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258];
const DISTANCES: [u16; 30] = [
    1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145,
    8193, 12289, 16385, 24577,
];
/// The order in which the lengths of the code for lengths come.
pub(crate) const ORDER: [usize; 19] = [16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15];

pub(crate) fn extra_of_length(code: usize) -> u32 {
    if !(8..28).contains(&code) {
        0
    } else {
        (code as u32 - 4) / 4
    }
}

pub(crate) fn extra_of_distance(code: usize) -> u32 {
    if code < 4 {
        0
    } else {
        (code as u32 - 2) / 2
    }
}

/// A Huffman code: how many symbols there are of each length, and the symbols in order.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Code {
    counts: [u16; 16],
    symbols: Vec<u16>,
}

impl Code {
    /// None: more symbols than there is room for, or fewer. `alone`: a single one with one bit will do.
    fn new(lengths: &[u8], alone: bool) -> Option<Code> {
        let mut counts = [0u16; 16];
        lengths.iter().for_each(|l| counts[*l as usize] += 1);
        counts[0] = 0;
        let mut left = 1i32;
        for n in &counts[1..] {
            left = left * 2 - *n as i32;
            if left < 0 {
                return None;
            }
        }
        let longest = counts.iter().rposition(|n| *n > 0).unwrap_or(0);
        if left > 0 && longest > 0 && !(alone && longest == 1) {
            return None;
        }
        let mut symbols: Vec<u16> = (0..lengths.len() as u16).filter(|s| lengths[*s as usize] > 0).collect();
        symbols.sort_by_key(|s| lengths[*s as usize]);
        Some(Code { counts, symbols })
    }
}

/// What comes next.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Next {
    Header,
    DictionaryName,
    /// It waits for the dictionary.
    Dictionary,
    Block,
    StoredLength,
    Stored(u32),
    TableSizes,
    /// The lengths of the code for lengths.
    Lengths(u32),
    /// The lengths of the two codes.
    Codes,
    Symbol,
    Literal(u8),
    /// The code of a length.
    Length(u16),
    Distance(u16),
    /// A length, and the code of a distance.
    DistanceExtra(u16, u16),
    /// So many, from so far back.
    Match(u16, u16),
    Check,
    Done,
    Bad,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Inflate {
    framed: bool,
    next: Next,
    last: bool,
    /// Bits that were taken from the input and not used: fewer than 8 when a call ends, unless more are waited for.
    hold: u64,
    bits: u32,
    sizes: [u16; 3],
    lengths: Vec<u8>,
    literals: Code,
    distances: Code,
    /// The last bytes of the output, up to twice the window.
    window: Vec<u8>,
    /// As zlib tells it.
    pub sum: u32,
    given: bool,
    pub message: Option<String>,
}

/// How a call ended.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum End {
    /// It needs more input or more room.
    More,
    Finished,
    NeedsDictionary,
    Bad,
}

/// Adler-32 (RFC 1950).
pub fn adler(sum: u32, bytes: &[u8]) -> u32 {
    let (mut a, mut b) = (sum & 0xffff, sum >> 16);
    // So many can be added before a sum is too large.
    for some in bytes.chunks(5552) {
        for x in some {
            a += *x as u32;
            b += a;
        }
        (a, b) = (a % 65521, b % 65521);
    }
    b << 16 | a
}

/// What each byte adds to a CRC of 32 bits by this polynomial.
pub(crate) const fn crc_table(by: u32) -> [u32; 256] {
    let mut t = [0; 256];
    let mut n = 0;
    while n < 256 {
        let (mut c, mut k) = (n as u32, 0);
        while k < 8 {
            c = if c & 1 != 0 { by ^ c >> 1 } else { c >> 1 };
            k += 1;
        }
        t[n] = c;
        n += 1;
    }
    t
}

/// CRC-32 (RFC 1952).
pub fn crc(sum: u32, bytes: &[u8]) -> u32 {
    const TABLE: [u32; 256] = crc_table(0xedb8_8320);
    !bytes.iter().fold(!sum, |c, b| TABLE[((c ^ *b as u32) & 0xff) as usize] ^ c >> 8)
}

/// The input of one call.
struct Input<'a> {
    bytes: &'a [u8],
    at: usize,
}

/// The input ended, or something is wrong with it.
enum Halt {
    Empty,
    Bad(&'static str),
}

impl Inflate {
    pub fn new(framed: bool) -> Inflate {
        Inflate {
            framed,
            next: if framed { Next::Header } else { Next::Block },
            last: false,
            hold: 0,
            bits: 0,
            sizes: [0; 3],
            lengths: Vec::new(),
            literals: Code::default(),
            distances: Code::default(),
            window: Vec::new(),
            sum: framed as u32,
            given: false,
            message: None,
        }
    }

    pub fn reset(&mut self) {
        // zlib leaves the sum of a stream without a frame as it is.
        let sum = if self.framed { 1 } else { self.sum };
        *self = Inflate { sum, ..Inflate::new(self.framed) };
    }

    /// Whether it was wanted, and the right one.
    pub fn set_dictionary(&mut self, bytes: &[u8]) -> bool {
        if self.framed && (self.next != Next::Dictionary || adler(1, bytes) != self.sum) {
            return false;
        }
        self.window.extend(bytes);
        self.trim();
        self.given = true;
        true
    }

    fn trim(&mut self) {
        if self.window.len() > 2 * WINDOW {
            self.window.drain(..self.window.len() - WINDOW);
        }
    }

    /// So many bits, which stay there. Takes no byte more than it has to.
    fn want(&mut self, input: &mut Input, n: u32) -> Result<u32, Halt> {
        while self.bits < n {
            let b = *input.bytes.get(input.at).ok_or(Halt::Empty)?;
            input.at += 1;
            self.hold |= (b as u64) << self.bits;
            self.bits += 8;
        }
        Ok((self.hold & ((1 << n) - 1)) as u32)
    }

    fn drop(&mut self, n: u32) {
        self.hold >>= n;
        self.bits -= n;
    }

    /// Of a code: the symbol and its length. The bits stay there.
    fn symbol(&mut self, input: &mut Input, of: impl Fn(&Inflate) -> &Code) -> Result<(Option<u16>, u32), Halt> {
        let (mut code, mut first, mut index) = (0u32, 0u32, 0u32);
        for n in 1..=15 {
            let all = self.want(input, n)?;
            code |= all >> (n - 1) & 1;
            let c = of(self);
            let count = c.counts[n as usize] as u32;
            if code < first + count {
                return Ok((Some(c.symbols[(index + code - first) as usize]), n));
            }
            // An incomplete code: this has one bit or none.
            if c.symbols.len() < 2 {
                return Ok((None, 1));
            }
            index += count;
            first = (first + count) << 1;
            code <<= 1;
        }
        unreachable!("a complete code has a symbol for all bits")
    }

    fn fixed(&mut self) {
        let mut lengths = [8u8; 288];
        lengths[144..256].fill(9);
        lengths[256..280].fill(7);
        self.literals = Code::new(&lengths, false).expect("the fixed code");
        self.distances = Code::new(&[5; 32], false).expect("the fixed code");
    }

    /// Decodes until the input or the room is used up. Answers how it ended and how much it took.
    pub fn run(&mut self, input: &[u8], out: &mut Vec<u8>, room: usize) -> (End, usize) {
        let mut input = Input { bytes: input, at: 0 };
        let from = out.len();
        let end = loop {
            match self.step(&mut input, out, from + room) {
                Ok(None) => {}
                Ok(Some(end)) => break end,
                Err(Halt::Empty) => break End::More,
                Err(Halt::Bad(why)) => {
                    self.message = Some(why.into());
                    self.next = Next::Bad;
                }
            }
        };
        (end, input.at)
    }

    fn put(&mut self, bytes: &[u8], out: &mut Vec<u8>) {
        out.extend(bytes);
        self.window.extend(bytes);
        self.trim();
        if self.framed {
            self.sum = adler(self.sum, bytes);
        }
    }

    fn step(&mut self, input: &mut Input, out: &mut Vec<u8>, full: usize) -> Result<Option<End>, Halt> {
        let room = full - out.len();
        self.next = match self.next {
            Next::Header => {
                let h = self.want(input, 16)?;
                if ((h & 0xff) << 8 | h >> 8) % 31 != 0 {
                    return Err(Halt::Bad("incorrect header check"));
                }
                if h & 15 != 8 {
                    return Err(Halt::Bad("unknown compression method"));
                }
                self.drop(4);
                if h >> 4 & 15 > 7 {
                    return Err(Halt::Bad("invalid window size"));
                }
                self.drop(12);
                self.sum = 1;
                if h & 0x2000 != 0 {
                    Next::DictionaryName
                } else {
                    Next::Block
                }
            }
            Next::DictionaryName => {
                self.sum = self.want(input, 32)?.swap_bytes();
                self.drop(32);
                Next::Dictionary
            }
            Next::Dictionary => {
                if !self.given {
                    return Ok(Some(End::NeedsDictionary));
                }
                self.sum = 1;
                Next::Block
            }
            Next::Block if self.last => {
                self.drop(self.bits % 8);
                if self.framed {
                    Next::Check
                } else {
                    Next::Done
                }
            }
            Next::Block => {
                let b = self.want(input, 3)?;
                self.last = b & 1 != 0;
                self.drop(3);
                match b >> 1 {
                    0 => Next::StoredLength,
                    1 => {
                        self.fixed();
                        Next::Symbol
                    }
                    2 => Next::TableSizes,
                    _ => return Err(Halt::Bad("invalid block type")),
                }
            }
            Next::StoredLength => {
                self.drop(self.bits % 8);
                let n = self.want(input, 32)?;
                if n & 0xffff != !n >> 16 {
                    return Err(Halt::Bad("invalid stored block lengths"));
                }
                self.drop(32);
                Next::Stored(n & 0xffff)
            }
            Next::Stored(0) => Next::Block,
            Next::Stored(n) => {
                let some = (n as usize).min(room).min(input.bytes.len() - input.at);
                if some == 0 {
                    return Ok(Some(End::More));
                }
                self.put(&input.bytes[input.at..input.at + some], out);
                input.at += some;
                Next::Stored(n - some as u32)
            }
            Next::TableSizes => {
                let s = self.want(input, 14)?;
                self.drop(14);
                self.sizes = [(s & 31) as u16 + 257, (s >> 5 & 31) as u16 + 1, (s >> 10) as u16 + 4];
                if self.sizes[0] > 286 || self.sizes[1] > 30 {
                    return Err(Halt::Bad("too many length or distance symbols"));
                }
                self.lengths = vec![0; 19];
                Next::Lengths(0)
            }
            Next::Lengths(n) if n < self.sizes[2] as u32 => {
                self.lengths[ORDER[n as usize]] = self.want(input, 3)? as u8;
                self.drop(3);
                Next::Lengths(n + 1)
            }
            Next::Lengths(_) => {
                self.literals = Code::new(&self.lengths, false).ok_or(Halt::Bad("invalid code lengths set"))?;
                self.lengths.clear();
                Next::Codes
            }
            Next::Codes if self.lengths.len() < (self.sizes[0] + self.sizes[1]) as usize => {
                // zlib takes a code without symbols for noughts here, and then finds no end of the block.
                let (s, n) = self.symbol(input, |i| &i.literals)?;
                let (value, times) = match s.unwrap_or(0) {
                    s @ 0..=15 => {
                        self.drop(n);
                        (s as u8, 1)
                    }
                    s => {
                        let (extra, least) = [(2, 3), (3, 3), (7, 11)][s as usize - 16];
                        let more = self.want(input, n + extra)? >> n;
                        self.drop(n);
                        let value = match self.lengths.last() {
                            None if s == 16 => return Err(Halt::Bad("invalid bit length repeat")),
                            Some(l) if s == 16 => *l,
                            _ => 0,
                        };
                        self.drop(extra);
                        (value, least + more as usize)
                    }
                };
                if self.lengths.len() + times > (self.sizes[0] + self.sizes[1]) as usize {
                    return Err(Halt::Bad("invalid bit length repeat"));
                }
                self.lengths.resize(self.lengths.len() + times, value);
                Next::Codes
            }
            Next::Codes => {
                if self.lengths[256] == 0 {
                    return Err(Halt::Bad("invalid code -- missing end-of-block"));
                }
                let (l, d) = self.lengths.split_at(self.sizes[0] as usize);
                self.literals = Code::new(l, true).ok_or(Halt::Bad("invalid literal/lengths set"))?;
                self.distances = Code::new(d, true).ok_or(Halt::Bad("invalid distances set"))?;
                Next::Symbol
            }
            Next::Symbol => {
                let (s, n) = self.symbol(input, |i| &i.literals)?;
                self.drop(n);
                match s {
                    Some(s @ 0..=255) => Next::Literal(s as u8),
                    Some(256) => Next::Block,
                    Some(s @ 257..=285) => Next::Length(s - 257),
                    _ => return Err(Halt::Bad("invalid literal/length code")),
                }
            }
            Next::Literal(b) => {
                if room == 0 {
                    return Ok(Some(End::More));
                }
                self.put(&[b], out);
                Next::Symbol
            }
            Next::Length(code) => {
                let extra = extra_of_length(code as usize);
                let more = self.want(input, extra)?;
                self.drop(extra);
                Next::Distance(LENGTHS[code as usize] + more as u16)
            }
            Next::Distance(length) => {
                let (s, n) = self.symbol(input, |i| &i.distances)?;
                self.drop(n);
                match s {
                    Some(s @ 0..=29) => Next::DistanceExtra(length, s),
                    _ => return Err(Halt::Bad("invalid distance code")),
                }
            }
            Next::DistanceExtra(length, code) => {
                let extra = extra_of_distance(code as usize);
                let more = self.want(input, extra)?;
                self.drop(extra);
                Next::Match(length, DISTANCES[code as usize] + more as u16)
            }
            Next::Match(0, _) => Next::Symbol,
            Next::Match(n, back) => {
                if room == 0 {
                    return Ok(Some(End::More));
                }
                if back as usize > self.window.len().min(WINDOW) {
                    return Err(Halt::Bad("invalid distance too far back"));
                }
                self.put(&[self.window[self.window.len() - back as usize]], out);
                Next::Match(n - 1, back)
            }
            Next::Check => {
                if self.want(input, 32)?.swap_bytes() != self.sum {
                    return Err(Halt::Bad("incorrect data check"));
                }
                self.drop(32);
                Next::Done
            }
            Next::Done => return Ok(Some(End::Finished)),
            Next::Bad => return Ok(Some(End::Bad)),
        };
        Ok(None)
    }
}
