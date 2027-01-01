//! What goes over the connection to a debugger: packets, and the numbers and texts in them. All as the JDWP specification
//! has it, the high byte first.

/// Why there is no answer: the protocol's own number.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) struct Refused(pub(crate) u16);

pub(crate) const NO_THREAD: Refused = Refused(10);
/// Its thread has something else to do first.
pub(crate) const NOT_STOPPED: Refused = Refused(13);
/// The protocol has only "internal" for it.
pub(crate) const STUCK: Refused = Refused(113);
pub(crate) const NO_OBJECT: Refused = Refused(20);
pub(crate) const NO_CLASS: Refused = Refused(21);
pub(crate) const NO_METHOD: Refused = Refused(23);
pub(crate) const NOT_READY: Refused = Refused(22);
pub(crate) const NO_PLACE: Refused = Refused(24);
pub(crate) const NO_FIELD: Refused = Refused(25);
pub(crate) const NO_FRAME: Refused = Refused(30);
pub(crate) const NO_MORE_FRAMES: Refused = Refused(31);
pub(crate) const OPAQUE_FRAME: Refused = Refused(32);
pub(crate) const MISMATCH: Refused = Refused(34);
pub(crate) const NO_SLOT: Refused = Refused(35);
pub(crate) const TWICE: Refused = Refused(40);
pub(crate) const NOT_HERE: Refused = Refused(99);
pub(crate) const ABSENT: Refused = Refused(101);
pub(crate) const WRONG: Refused = Refused(103);
pub(crate) const NO_TEXT: Refused = Refused(506);
pub(crate) const NO_ARRAY: Refused = Refused(508);
pub(crate) const NO_COUNT: Refused = Refused(512);
pub(crate) const PAST_ITS_END: Refused = Refused(503);

/// What a side says first, and the other says too.
pub const GREETING: &[u8; 14] = b"JDWP-Handshake";

/// The bytes of a packet before its data.
const HEAD: usize = 11;
/// No debugger sends more: the longest have class files.
const MOST: usize = 64 << 20;

/// What a debugger asks for.
#[derive(Clone, PartialEq, Eq, Debug)]
pub(crate) struct Asked {
    pub(crate) id: u32,
    /// The command set and the command.
    pub(crate) what: (u8, u8),
    pub(crate) data: Vec<u8>,
}

/// The first whole packet of these bytes, taken from them, if all of it has come. An error if these are no packets: nobody can tell
/// where the next would begin.
pub fn packet(of: &mut Vec<u8>) -> Result<Option<Vec<u8>>, String> {
    let Some(length) = of.first_chunk() else { return Ok(None) };
    let length = u32::from_be_bytes(*length) as usize;
    if !(HEAD..=MOST).contains(&length) {
        return Err(format!("a packet of {length} bytes: expected {HEAD} to {MOST}"));
    }
    Ok((of.len() >= length).then(|| of.drain(..length).collect()))
}

impl Asked {
    /// None: it is an answer, or no packet.
    pub(crate) fn of(packet: &[u8]) -> Option<Asked> {
        let (head, data) = packet.split_at_checked(HEAD)?;
        let id = u32::from_be_bytes([head[4], head[5], head[6], head[7]]);
        (head[8] & 0x80 == 0).then(|| Asked { id, what: (head[9], head[10]), data: data.to_vec() })
    }

    pub(crate) fn answered(&self, with: Result<Out, Refused>) -> Vec<u8> {
        let (error, data) = match with {
            Ok(out) => (0, out.0),
            Err(Refused(error)) => (error, vec![]),
        };
        packed(self.id, 0x80, error, data)
    }
}

/// A command of ours to the debugger: some events.
pub(crate) fn told(id: u32, data: Out) -> Vec<u8> {
    packed(id, 0, 64 << 8 | 100, data.0)
}

fn packed(id: u32, flags: u8, last: u16, data: Vec<u8>) -> Vec<u8> {
    let mut all = Out::default();
    all.int((HEAD + data.len()) as i32).int(id as i32).byte(flags).short(last);
    all.0.extend(data);
    all.0
}

#[derive(Clone, PartialEq, Eq, Debug, Default)]
pub(crate) struct Out(pub(crate) Vec<u8>);

impl Out {
    pub(crate) fn byte(&mut self, b: u8) -> &mut Out {
        self.0.push(b);
        self
    }

    /// Nothing more, where nothing is wanted.
    pub(crate) fn end(&self) {}

    pub(crate) fn truth(&mut self, b: bool) -> &mut Out {
        self.byte(b as u8)
    }

    pub(crate) fn short(&mut self, n: u16) -> &mut Out {
        self.0.extend(n.to_be_bytes());
        self
    }

    pub(crate) fn int(&mut self, n: i32) -> &mut Out {
        self.0.extend(n.to_be_bytes());
        self
    }

    pub(crate) fn count(&mut self, n: usize) -> &mut Out {
        self.int(n as i32)
    }

    /// A long, or the number of an object, a class, a method and so on: all have eight bytes.
    pub(crate) fn long(&mut self, n: i64) -> &mut Out {
        self.0.extend(n.to_be_bytes());
        self
    }

    pub(crate) fn text(&mut self, t: &str) -> &mut Out {
        self.count(t.len());
        self.0.extend(t.as_bytes());
        self
    }
}

/// The data of a packet, read from the front.
pub(crate) struct In<'a>(pub(crate) &'a [u8]);

impl In<'_> {
    fn take<const N: usize>(&mut self) -> Result<[u8; N], Refused> {
        let (first, rest) = self.0.split_first_chunk().ok_or(WRONG)?;
        self.0 = rest;
        Ok(*first)
    }

    pub(crate) fn byte(&mut self) -> Result<u8, Refused> {
        self.take().map(|b: [u8; 1]| b[0])
    }

    pub(crate) fn int(&mut self) -> Result<i32, Refused> {
        self.take().map(i32::from_be_bytes)
    }

    pub(crate) fn long(&mut self) -> Result<i64, Refused> {
        self.take().map(i64::from_be_bytes)
    }

    /// How many of something follow.
    pub(crate) fn count(&mut self) -> Result<usize, Refused> {
        usize::try_from(self.int()?).map_err(|_| WRONG)
    }

    pub(crate) fn text(&mut self) -> Result<String, Refused> {
        let n = self.count()?;
        let (text, rest) = self.0.split_at_checked(n).ok_or(WRONG)?;
        self.0 = rest;
        Ok(String::from_utf8_lossy(text).into_owned())
    }

    /// So many bytes of a value, as a number: the low bytes of it, with its sign.
    pub(crate) fn number(&mut self, size: u8) -> Result<i64, Refused> {
        Ok(match size {
            1 => self.byte()? as i8 as i64,
            2 => i16::from_be_bytes(self.take()?) as i64,
            4 => self.int()? as i64,
            _ => self.long()?,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_packet_is_taken_once_it_is_whole() {
        let mut data = Out::default();
        data.text("ab").long(-2);
        let whole = packed(7, 0, 1 << 8 | 13, data.0);
        let mut come = whole[..12].to_vec();
        assert_eq!(packet(&mut come), Ok(None));
        come.extend(&whole[12..]);
        come.push(9);
        let asked = Asked::of(&packet(&mut come).unwrap().unwrap()).unwrap();
        assert_eq!((asked.id, asked.what, come), (7, (1, 13), vec![9]));
        let mut data = In(&asked.data);
        assert_eq!((data.text().unwrap().as_str(), data.long()), ("ab", Ok(-2)));
        assert_eq!(data.byte(), Err(WRONG));
        for wrong in [10, MOST as u32 + 1] {
            assert!(packet(&mut wrong.to_be_bytes().to_vec()).is_err());
        }
        assert_eq!(asked.answered(Err(NO_CLASS)), [0, 0, 0, 11, 0, 0, 0, 7, 0x80, 0, 21]);
    }
}
