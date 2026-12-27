//! What the native methods of `java.util.zip` do. Simple: each call is one step, that reads all of its input; what it
//! made is then stored byte by byte.

pub mod deflate;
pub mod inflate;

use crate::guest::{stop, Bytes, Request, Stop};
use crate::jvm::link::{call, SPECIAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, If, Ins, Jvm, Ref, Trouble, Ty};
use crate::os::sys::Left;
use crate::zip::deflate::Deflate;
use crate::zip::inflate::{adler, crc, Inflate};
use serde::{Deserialize, Serialize};
use Ins::*;

const WRONG_DATA: &str = "java/util/zip/DataFormatException";

/// What zlib keeps of a stream; Java has a number for it.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Stream {
    Deflate(Box<Deflate>),
    Inflate(Box<Inflate>),
}

/// What each needs on the stack, the last on top. A place in memory is an array and an index, or 0 and an address.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Zip {
    /// Sum, place in memory, how many: the new sum.
    Crc,
    Adler,
    /// Sum, byte.
    CrcOne,
    AdlerOne,
    /// Level, strategy, without a frame?: a stream.
    Deflater,
    /// Without a frame?: a stream.
    Inflater,
    /// Stream, place in memory, how many: 1 if it was taken.
    Dictionary,
    /// Stream, input and output as a place in memory and how many each, flush, params: what Java wants to know.
    Deflate,
    /// Stream, input and output: how much was read, how much written, and what Java wants to know, or -1 for bad data.
    Inflate,
    /// Stream.
    Sum,
    Reset,
    End,
}

impl Zip {
    fn operands(self) -> usize {
        match self {
            Zip::Crc | Zip::Adler | Zip::Dictionary => 4,
            Zip::CrcOne | Zip::AdlerOne => 2,
            Zip::Deflater => 3,
            Zip::Deflate => 9,
            Zip::Inflate => 7,
            Zip::Inflater | Zip::Sum | Zip::Reset | Zip::End => 1,
        }
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        let o = &slots[slots.len() - self.operands()..];
        Ok(match self {
            Zip::Crc | Zip::Adler | Zip::Dictionary | Zip::Deflate | Zip::Inflate => {
                if matches!(self, Zip::Deflate | Zip::Inflate) {
                    jvm.zip_place(&o[4..7])?;
                }
                Request::Peek(Bytes::At { from: jvm.zip_place(&o[1..4])?, count: o[3] as u32 })
            }
            _ => Request::Own,
        })
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, input: Vec<u8>) -> Result<Left, Stop> {
        let o = slots.split_off(slots.len() - self.operands());
        let to = match self {
            Zip::Deflate | Zip::Inflate => {
                jvm.zip_place(&o[4..7]).map_err(|_| Stop("a place that was there".into()))?
            }
            _ => 0,
        };
        let mut left = Left::Nothing;
        let new = |jvm: &mut Jvm, s: Stream| {
            let n = jvm.streams.last_key_value().map_or(1, |l| l.0 + 1);
            jvm.streams.insert(n, s);
            n
        };
        match self {
            Zip::Crc => slots.push(crc(o[0] as u32, &input) as i32 as i64),
            Zip::Adler => slots.push(adler(o[0] as u32, &input) as i32 as i64),
            Zip::CrcOne => slots.push(crc(o[0] as u32, &[o[1] as u8]) as i32 as i64),
            Zip::AdlerOne => slots.push(adler(o[0] as u32, &[o[1] as u8]) as i32 as i64),
            Zip::Deflater => {
                let made = Deflate::new(o[0] as i32, o[1] as u32, o[2] == 0);
                slots.push(new(jvm, Stream::Deflate(Box::new(made))));
            }
            Zip::Inflater => slots.push(new(jvm, Stream::Inflate(Box::new(Inflate::new(o[0] == 0))))),
            Zip::End => drop(jvm.streams.remove(&o[0])),
            Zip::Sum | Zip::Reset | Zip::Dictionary | Zip::Deflate | Zip::Inflate => {
                let Some(s) = jvm.streams.get_mut(&o[0]) else {
                    return stop(format!("a stream of zlib's that isn't there: {self:?} {o:?}"));
                };
                match (self, s) {
                    (Zip::Sum, Stream::Deflate(s)) => slots.push(s.sum as i32 as i64),
                    (Zip::Sum, Stream::Inflate(s)) => slots.push(s.sum as i32 as i64),
                    (Zip::Reset, Stream::Deflate(s)) => s.reset(),
                    (Zip::Reset, Stream::Inflate(s)) => s.reset(),
                    (Zip::Dictionary, Stream::Deflate(s)) => slots.push(s.dictionary(&input) as i64),
                    (Zip::Dictionary, Stream::Inflate(s)) => slots.push(s.dictionary(&input) as i64),
                    (Zip::Deflate, Stream::Deflate(s)) => {
                        // Java's params: the level, two bits of strategy, and whether they are to be set.
                        let (params, room) = (o[8] as i32, o[6] as usize);
                        let sets = params & 1 != 0;
                        let made = if sets {
                            s.change(&input, room, params >> 3, params as u32 >> 1 & 3)
                        } else {
                            s.run(&input, room, o[7] as u32)
                        };
                        let how = match made.end {
                            deflate::End::Wrong => -1,
                            deflate::End::Finished => 1 << 62,
                            deflate::End::Nothing if sets => i64::MIN,
                            _ => 0,
                        };
                        slots.push(how | made.took as i64 | (made.out.len() as i64) << 31);
                        left = Left::Store(to, made.out);
                    }
                    (Zip::Inflate, Stream::Inflate(s)) => {
                        let mut out = Vec::new();
                        let (end, took) = s.run(&input, &mut out, o[6] as usize);
                        slots.extend([took as i64, out.len() as i64]);
                        let how = match end {
                            inflate::End::More => 0,
                            inflate::End::Finished => 1 << 62,
                            inflate::End::NeedsDictionary => i64::MIN,
                            inflate::End::Bad => -1,
                        };
                        slots.push(how | took as i64 | (out.len() as i64) << 31);
                        left = Left::Store(to, out);
                    }
                    _ => return stop("a stream of zlib's that is the other kind"),
                }
            }
        }
        Ok(left)
    }
}

impl Jvm {
    /// Java has checked it, and gives nothing to be read or written with any place.
    fn zip_place(&self, o: &[i64]) -> Result<u64, Trouble> {
        if o[2] == 0 {
            Ok(0)
        } else {
            self.bytes_at(o[0], o[1], o[2])
        }
    }

    pub(crate) fn zip_message(&self, stream: i64) -> String {
        match self.streams.get(&stream) {
            Some(Stream::Inflate(s)) => s.message.clone().unwrap_or_default(),
            _ => String::new(),
        }
    }

    pub(crate) fn zip_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (name, descriptor) = method.split_once('(')?;
        let class = class.strip_prefix("java/util/zip/")?;
        // An array and an index, or an address, from this local on, and how many.
        let place = |at: u16, buffer: bool| {
            if buffer {
                [Const(0), Local(at), Local(at + 2)]
            } else {
                [Local(at), Local(at + 1), Local(at + 2)]
            }
        };
        let (all, one) = if class == "CRC32" { (Zip::Crc, Zip::CrcOne) } else { (Zip::Adler, Zip::AdlerOne) };
        let mut code = Code::new(&[]);
        Some(match (class, name) {
            ("CRC32" | "Adler32", "update") if descriptor == "II)I" => {
                vec![Local(0), Local(1), Ins::Zip(one), ReturnValue]
            }
            ("CRC32", "updateBytes0") | ("Adler32", "updateBytes") => {
                code.add(&[Local(0)]).add(&place(1, false)).add(&[Ins::Zip(all), ReturnValue]).end()
            }
            ("CRC32", "updateByteBuffer0") | ("Adler32", "updateByteBuffer") => {
                // An address and where from there.
                code.add(&[Local(0), Const(0), LocalWide(1), Local(3), Const(0), Do(Ty::Long, self::Do::Add), Pop(1)]);
                code.add(&[Local(4), Ins::Zip(all), ReturnValue]).end()
            }
            ("Deflater", "init") => {
                let throw = Call(self.thrower("java/lang/IllegalArgumentException", None));
                code.add(&[Local(0), Const(-1), IfTwo(self::If::Lt, label(0))]);
                code.add(&[Local(0), Const(9), IfTwo(self::If::Le, label(1))]).mark(0).add(&[throw]).mark(1);
                code.add(&[Local(0), Local(1), Local(2), Ins::Zip(Zip::Deflater), Const(0), ReturnWide]).end()
            }
            ("Inflater", "init") => vec![Local(0), Ins::Zip(Zip::Inflater), Const(0), ReturnWide],
            ("Deflater" | "Inflater", "getAdler") if descriptor == "J)I" => {
                vec![Local(0), Ins::Zip(Zip::Sum), ReturnValue]
            }
            ("Deflater" | "Inflater", "reset") if descriptor == "J)V" => vec![Local(0), Ins::Zip(Zip::Reset), Return],
            ("Deflater" | "Inflater", "end") if descriptor == "J)V" => vec![Local(0), Ins::Zip(Zip::End), Return],
            ("Deflater" | "Inflater", "setDictionary" | "setDictionaryBuffer") if descriptor.starts_with('J') => {
                let throw = Call(self.thrower("java/lang/IllegalArgumentException", None));
                code.add(&[Local(0)]).add(&place(2, name.ends_with("Buffer"))).add(&[Ins::Zip(Zip::Dictionary)]);
                code.add(&[If(self::If::Ne, label(0)), throw]).mark(0).add(&[Return]).end()
            }
            ("Inflater", "inflateBytesBytes" | "inflateBytesBuffer" | "inflateBufferBytes" | "inflateBufferBuffer") => {
                let this = "java/util/zip/Inflater";
                let (took, wrote) = (self.put(this, "inputConsumed", "I"), self.put(this, "outputConsumed", "I"));
                let init = self.refer(call(SPECIAL, WRONG_DATA, "<init>(Ljava/lang/String;)V"));
                code.add(&[Local(1)]).add(&place(3, name.starts_with("inflateBuffer")));
                code.add(&place(6, name.ends_with("Buffer"))).add(&[Ins::Zip(Zip::Inflate), SetLocal(5)]);
                code.add(&[Local(5), Const(-1), IfTwo(self::If::Eq, label(0)), Local(5), Const(0), ReturnWide]).mark(0);
                code.add(&[SetLocal(8), SetLocal(7), Local(0), Local(7), took, Local(0), Local(8), wrote]);
                code.add(&[self.refer(Ref::New(WRONG_DATA.into())), Dup(1, 0), Local(1), ZipMessage, init, Throw]).end()
            }
            ("Deflater", "deflateBytesBytes" | "deflateBytesBuffer" | "deflateBufferBytes" | "deflateBufferBuffer") => {
                let throw = Call(self.thrower("java/lang/InternalError", Some("stream error".into())));
                code.add(&[Local(1)]).add(&place(3, name.starts_with("deflateBuffer")));
                code.add(&place(6, name.ends_with("Buffer"))).add(&[Local(9), Local(10), Ins::Zip(Zip::Deflate)]);
                code.add(&[SetLocal(5), Local(5), Const(-1), IfTwo(self::If::Ne, label(0)), throw]).mark(0);
                code.add(&[Local(5), Const(0), ReturnWide]).end()
            }
            _ => return None,
        })
    }
}
