//! What Android's library takes from BoringSSL: the digests behind `MessageDigest`, and the large numbers behind
//! `BigInteger`. What it does with bytes in general goes in steps: arrays become things of its own, a [`Does`] makes of those
//! another, and that goes into an array.

pub(crate) mod asn1;
pub(crate) mod ciphers;
mod code;
mod errors;
pub(crate) mod keys;
mod objects;
pub(crate) mod quantum;
pub(crate) mod tls;
pub(crate) mod x509;

use crate::guest::{Bytes, Request};
use crate::jvm::android::{units_in, Next};
use crate::jvm::slots::Slots;
use crate::jvm::{Element, Ins, Jvm, Trouble};
use asn1::Asn1;
use ciphers::{Cipher, Given};
use determino_base::crypto::big::{divided, power, product, trimmed};
use determino_base::crypto::digests::{with_key, Sum, KINDS};
use keys::Keys;
pub(crate) use objects::Objects;
use objects::{part, room, Sums, Thing};
use quantum::Quantum;
use serde::{Deserialize, Serialize};
use tls::{Engine, Links};
use x509::Papers;
use Ins::*;

const CRYPTO: &str = "com/android/org/conscrypt/NativeCrypto";
const WRONG: &str = "java/lang/ArithmeticException";

/// An object of the library's goes by its number.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Crypto {
    /// Of a digest's or a key's sum, and of a number.
    New,
    NewNumber,
    /// Of any.
    Frees,
    /// A name: the digest's number, or -1.
    Named,
    Size,
    /// A sum and a digest's number.
    Begins,
    /// The same, and a key in an array.
    BeginsWithKey,
    /// A sum, an array or null, from where, how many.
    Adds,
    /// To this one from that.
    Copies,
    /// A sum, an array, from where there: the size.
    Ends,
    /// Of one with a key: a new array.
    EndsWithKey,
    /// Of one with a key: as it was before the first byte.
    BeginsAnew,
    /// A number, an array of `int`, how many of them, and whether it is below 0.
    Sets,
    /// A new array of a number's.
    Tells,
    /// Where it goes, and two numbers.
    Times,
    /// Where it goes and what is left, a number and by what.
    Divided,
    /// Where it goes, a number, its exponent, and by what: what is left.
    Power,
    /// An array as a thing, or 0 for null; or null is an error.
    Reads {
        needs: bool,
    },
    /// A String's text as a thing, in UTF-8.
    Text,
    /// The same of memory outside the heap: the address, from where there, and where it ends.
    ReadsAt,
    /// A thing into an array, from where there, or to an address and so many further: how many bytes.
    Writes,
    WritesAt,
    /// A thing as a new array.
    Hands,
    /// Numbers as a new array of these, or null for 0.
    AsArray(Element),
    Does(Does),
}

/// What it does without the machine's memory: a thing for each array.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Does {
    /// A name: the cipher's number.
    CipherNamed,
    VectorSize,
    NewCipher,
    /// A context, a cipher or 0, key, vector, and whether it enciphers.
    CipherBegins,
    /// A context, what there is, from where in it, how many, and the size of where it goes and from where.
    CipherTakes,
    CipherEnds,
    KeySize,
    Padding,
    BlockSize,
    RestSize,
    HasLast,
    /// A cipher, key, the tag's size, the size of where it goes and from where, nonce, what there is, from where in it, how
    /// many, and what stands beside it.
    Seals {
        back: bool,
    },
    NewCmac,
    CmacBegins,
    CmacAdds,
    CmacEnds,
    CmacBeginsAnew,
    /// What there is, from where, how many, key, nonce, and the first block's number.
    ChaCha20,
    /// Password, salt, how often, blocks, how many at once, and how many bytes.
    Scrypt,
    /// A method by its name: how many operands, and which of them are things of bytes, a bit for each.
    Call(Calls, u8, u16),
    /// This one of the arrays, as a thing of bytes; 0 for one that isn't there.
    Part(u8),
    /// A thing of arrays: how many there are; this one of them, as a thing of bytes; this byte of this one.
    Count,
    PartAt,
    ByteAt,
    /// This one of numbers.
    NumberAt,
    /// A stream of Java's, and whether its end is one.
    NewStream,
    StreamObject,
    /// What a method reads from a stream: the stream, and the method's other argument.
    Begins(Papers),
    /// How many bytes a stream wants next, or 0.
    Wants,
    /// A stream, an array as a thing, and how many came into it.
    Takes,
    /// The next bytes to print, as a thing, or 0.
    NextWrite,
    /// What a key of Java's is asked: which method, or 0; the key; the padding; and the bytes, as a thing.
    Asked(u8),
    /// The same, and a thing of what came back or 0: a thing of what comes of it.
    Answers,
    /// A thing of arrays with none yet, and one more for it: a thing of bytes, or 0 for null.
    NewParts,
    AddsPart,
    /// A call on a connection: see `tls/engine.rs`.
    EngineBegins(Engine),
    EngineSteps,
    EngineArgument(u8),
    EngineHears,
    EngineThrew,
    EngineEnds,
    WireTakes,
    WireGives,
}

/// The methods that take their arguments as they come.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Calls {
    Keys(Keys),
    Asn1(Asn1),
    Papers(Papers),
    Quantum(Quantum),
    Links(Links),
}

impl Calls {
    fn named(name: &str) -> Option<Calls> {
        let keys = Keys::named(name).map(Calls::Keys);
        let other = || Asn1::named(name).map(Calls::Asn1).or_else(|| Papers::named(name).map(Calls::Papers));
        let others = || Quantum::named(name).map(Calls::Quantum).or_else(|| Links::named(name).map(Calls::Links));
        keys.or_else(other).or_else(others)
    }

    /// Whether it wants something by chance, as its last operand.
    fn draws(self) -> bool {
        match self {
            Calls::Keys(k) => k.draws(),
            Calls::Quantum(q) => q.draws(),
            _ => false,
        }
    }

    fn goes(self, all: &mut Objects, operands: &[i64]) -> Result<Option<i64>, Trouble> {
        match self {
            Calls::Keys(k) => k.goes(all, operands),
            Calls::Asn1(a) => a.goes(all, operands),
            Calls::Papers(p) => p.goes(all, operands),
            Calls::Quantum(q) => q.goes(all, operands),
            Calls::Links(l) => l.goes(all, operands),
        }
    }
}

fn scrypt(password: &[u8], salt: &[u8], n: i64, r: i64, p: i64, size: i64) -> Result<Vec<u8>, Trouble> {
    let fails = |number: u32, name| {
        ciphers::fails("java/lang/RuntimeException", 0x0600_0000 | number, "public key routines", name)
    };
    let most = (1 << 30) - 1;
    if r <= 0 || p <= 0 || p > most / r || n < 2 || n & (n - 1) != 0 || r < 2 && n >= 1 << (16 * r) {
        return Err(fails(133, "INVALID_PARAMETERS"));
    }
    // Twice what the blocks take, and those that are kept.
    if (p + n + 1) * 128 * r > 1 << 29 {
        return Err(fails(132, "MEMORY_LIMIT_EXCEEDED"));
    }
    let [n, r, p, size] = [n, r, p, size].map(|n| n as usize);
    Ok(determino_base::crypto::ciphers::scrypt(password, salt, n, r, p, size))
}

impl Does {
    fn operands(self) -> usize {
        match self {
            Does::NewCipher | Does::NewCmac | Does::NewParts => 0,
            Does::CipherNamed
            | Does::VectorSize
            | Does::BlockSize
            | Does::RestSize
            | Does::HasLast
            | Does::CmacEnds
            | Does::CmacBeginsAnew => 1,
            Does::KeySize | Does::Padding | Does::CmacBegins => 2,
            Does::CipherEnds => 3,
            Does::CmacAdds => 4,
            Does::CipherBegins => 5,
            Does::CipherTakes | Does::ChaCha20 | Does::Scrypt => 6,
            Does::Seals { .. } => 10,
            Does::Call(_, operands, _) => operands.into(),
            Does::Part(_) | Does::Count | Does::StreamObject | Does::Wants | Does::NextWrite | Does::Asked(_) => 1,
            Does::PartAt | Does::NumberAt | Does::NewStream | Does::Begins(_) | Does::Answers => 2,
            Does::ByteAt | Does::Takes => 3,
            Does::EngineSteps | Does::EngineArgument(_) | Does::EngineThrew | Does::EngineEnds => 1,
            Does::AddsPart => 2,
            Does::EngineHears => 4,
            Does::WireTakes | Does::WireGives => 5,
            Does::EngineBegins(_) => 6,
        }
    }

    /// Whether it leaves something: a number, or a thing of bytes.
    fn goes(self, all: &mut Objects, o: &[i64]) -> Result<Option<i64>, Trouble> {
        let made = match self {
            Does::Call(call, _, arrays) => {
                let made = call.goes(all, o);
                // Also what wasn't asked for.
                let arrays = (0..o.len()).filter(|i| arrays >> i & 1 != 0);
                arrays.for_each(|i| drop(all.things.remove(&o[i])));
                return made;
            }
            Does::Part(i) => {
                if let Some(Thing::Side(_, sent)) = all.things.get_mut(&o[0]) {
                    let sent = std::mem::take(sent);
                    return Ok(Some(all.adds(Thing::Bytes(sent))));
                }
                let Some(Thing::Parts(parts)) = all.things.get_mut(&o[0]) else { unreachable!("made just before") };
                let Some(one) = parts[i as usize].take() else { return Ok(Some(0)) };
                one
            }
            Does::Count | Does::PartAt | Does::ByteAt => {
                let Some(Thing::Parts(parts)) = all.things.get(&o[0]) else { unreachable!("made just before") };
                let one = |i: i64| parts[i as usize].as_deref();
                match self {
                    Does::Count => return Ok(Some(parts.len() as i64)),
                    Does::ByteAt => return Ok(Some(one(o[1]).expect("there")[o[2] as usize] as i64)),
                    _ => one(o[1]).expect("there").to_vec(),
                }
            }
            Does::NumberAt => {
                let Some(Thing::Numbers(n)) = all.things.get(&o[0]) else { unreachable!("made just before") };
                return Ok(Some(n[o[1] as usize]));
            }
            Does::NewStream => return all.adds_stream(o[0], o[1] != 0),
            Does::StreamObject => return Ok(Some(all.stream(o[0])?.object())),
            Does::Begins(method) => return method.begins(all, o[0], o[1]).map(|()| None),
            Does::Asked(which) => match all.things.get_mut(&o[0]) {
                Some(Thing::ForJava(a)) if which == 3 => a.text(),
                Some(Thing::ForJava(a)) => return Ok(Some(a.tells(which))),
                _ => return Ok(Some(0)),
            },
            Does::Answers => {
                let answer = all.bytes(o[1]);
                let Some(Thing::ForJava(asks)) = all.things.remove(&o[0]) else { unreachable!("asked just before") };
                asks.answered(answer)?
            }
            Does::NewParts => return Ok(Some(all.adds(Thing::Parts(vec![])))),
            Does::AddsPart => {
                let one = all.bytes(o[1]);
                let Some(Thing::Parts(parts)) = all.things.get_mut(&o[0]) else { unreachable!("made just before") };
                parts.push(one);
                return Ok(None);
            }
            Does::EngineBegins(what) => return all.engine_begins(what, o),
            Does::EngineSteps => return all.engine_steps(o[0]),
            Does::EngineArgument(which) => return all.engine_argument(o[0], which),
            Does::EngineHears => return all.engine_hears(o).map(|()| None),
            Does::EngineThrew => return all.engine_threw(o[0]),
            Does::EngineEnds => return all.engine_ends(o[0]),
            Does::WireTakes => return all.wire_takes(o),
            Does::WireGives => return all.wire_gives(o),
            Does::Wants => return Ok(Some(all.stream(o[0])?.wants())),
            Does::Takes => {
                let mut read = all.bytes(o[1]).unwrap_or_default();
                read.truncate(o[2].max(0) as usize);
                all.stream(o[0])?.takes(read);
                return Ok(None);
            }
            Does::NextWrite => match all.stream(o[0])?.next()? {
                Some(bytes) => bytes,
                None => return Ok(Some(0)),
            },
            Does::CipherNamed => {
                return Ok(Some(ciphers::named(&String::from_utf8_lossy(&all.bytes(o[0]).unwrap_or_default()))))
            }
            Does::VectorSize => return Ok(Some(ciphers::vector_size(o[0]))),
            Does::NewCipher => return Ok(Some(all.adds(Thing::Cipher(Cipher::default())))),
            Does::NewCmac => return Ok(Some(all.adds(Thing::Cmac(vec![], vec![])))),
            Does::CipherBegins => {
                let (key, vector) = (all.bytes(o[2]), all.bytes(o[3]));
                all.cipher(o[0])?.begins(o[1], key.as_deref(), vector.as_deref(), o[4] == 0)?;
                return Ok(None);
            }
            Does::CipherTakes => {
                let given = all.bytes(o[1]).unwrap_or_default();
                let (given, room) = (part(&given, o[2], o[3], "inBytes")?, room(o[4], o[5], "outBytes")?);
                all.cipher(o[0])?.takes(given, room)?
            }
            Does::CipherEnds => {
                let room = room(o[1], o[2], "outBytes")?;
                all.cipher(o[0])?.ends(room)?
            }
            Does::KeySize => {
                all.cipher(o[0])?.sets_key_size(o[1] as usize)?;
                return Ok(None);
            }
            Does::Padding => {
                all.cipher(o[0])?.sets_padding(o[1] != 0);
                return Ok(None);
            }
            Does::BlockSize => return Ok(Some(all.cipher(o[0])?.block() as i64)),
            Does::RestSize => return Ok(Some(all.cipher(o[0])?.rest.len() as i64)),
            Does::HasLast => return Ok(Some(all.cipher(o[0])?.last.is_some() as i64)),
            Does::Seals { back } => {
                let [key, nonce, text, beside] = [1, 5, 6, 9].map(|i| all.bytes(o[i]).unwrap_or_default());
                let room = room(o[3], o[4], "out")?;
                let text = part(&text, o[7], o[8], "in")?;
                let given = Given { key: &key, tag: o[2] as u32 as usize, nonce: &nonce, beside: &beside, text };
                ciphers::seals(o[0], &given, back, room)?
            }
            Does::CmacBegins => {
                let key = all.bytes(o[1]).unwrap_or_default();
                if !matches!(key.len(), 16 | 24 | 32) {
                    let says = "CMAC_Init: Unsupported key length";
                    return Err(Trouble::Throw("java/lang/IllegalArgumentException", Some(says.into())));
                }
                let (to, since) = all.cmac(o[0])?;
                (*to, *since) = (key, vec![]);
                return Ok(None);
            }
            Does::CmacAdds => {
                let given = all.bytes(o[1]).unwrap_or_default();
                all.cmac(o[0])?.1.extend(part(&given, o[2], o[3], "inBytes")?);
                return Ok(None);
            }
            Does::CmacEnds => {
                let (key, since) = all.cmac(o[0])?;
                let aes = determino_base::crypto::ciphers::Aes::new(key);
                let none = || crate::guest::Stop("a CMAC without a key on Android isn't modelled".into());
                determino_base::crypto::ciphers::cmac(&aes.ok_or_else(none)?, since).to_vec()
            }
            Does::CmacBeginsAnew => {
                all.cmac(o[0])?.1.clear();
                return Ok(None);
            }
            Does::ChaCha20 => {
                let [given, key, nonce] = [0, 3, 4].map(|i| all.bytes(o[i]).unwrap_or_default());
                let mut out = part(&given, o[1], o[2], "in")?.to_vec();
                let (Ok(key), Ok(nonce)) = (key[..].try_into(), nonce[..].try_into()) else {
                    // The library asks for these sizes before.
                    return Err(
                        crate::guest::Stop("ChaCha20 with a key or nonce of another size on Android".into()).into()
                    );
                };
                determino_base::crypto::ciphers::chacha20(key, nonce, o[5] as u32, &mut out);
                out
            }
            Does::Scrypt => {
                let [password, salt] = [0, 1].map(|i| all.bytes(o[i]).unwrap_or_default());
                scrypt(&password, &salt, o[2], o[3], o[4], o[5])?
            }
        };
        Ok(Some(all.adds(Thing::Bytes(made))))
    }
}

/// As `GetStringUTFChars` writes a text: UTF-8, but a zero as two bytes, and half a pair like any other character.
fn as_c_has_it(units: &[u16]) -> Vec<u8> {
    let mut all = vec![];
    for one in char::decode_utf16(units.iter().copied()) {
        match one {
            Ok('\0') => all.extend([0xc0, 0x80]),
            Ok(c) => all.extend(c.encode_utf8(&mut [0; 4]).bytes()),
            Err(half) => {
                let c = half.unpaired_surrogate();
                all.extend([0xe0 | (c >> 12) as u8, 0x80 | (c >> 6 & 0x3f) as u8, 0x80 | (c & 0x3f) as u8]);
            }
        }
    }
    all
}

impl Crypto {
    fn operands(self) -> usize {
        match self {
            Crypto::New | Crypto::NewNumber => 0,
            Crypto::Frees | Crypto::Named | Crypto::Size | Crypto::EndsWithKey | Crypto::BeginsAnew | Crypto::Tells => {
                1
            }
            Crypto::Reads { .. } | Crypto::Text | Crypto::Hands | Crypto::AsArray(_) => 1,
            Crypto::Begins | Crypto::Copies => 2,
            Crypto::BeginsWithKey | Crypto::Ends | Crypto::Times => 3,
            Crypto::ReadsAt | Crypto::Writes | Crypto::WritesAt => 3,
            Crypto::Does(d) => d.operands(),
            Crypto::Adds | Crypto::Sets | Crypto::Divided | Crypto::Power => 4,
        }
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        let o = &slots[slots.len() - self.operands()..];
        Ok(Request::Peek(match self {
            Crypto::Named | Crypto::Text => jvm.text_in_object(o[0])?,
            Crypto::BeginsWithKey if o[2] != 0 => jvm.whole(o[2])?,
            Crypto::Adds if o[3] > 0 => Bytes::At { from: jvm.bytes_at(o[1], o[2], o[3])?, count: o[3] as u32 },
            Crypto::Sets if o[2] > 0 => {
                Bytes::At { from: o[1] as u64 + jvm.first(Element::Int), count: o[2] as u32 * 4 }
            }
            Crypto::Reads { .. } if o[0] != 0 => jvm.whole(o[0])?,
            Crypto::Reads { needs: true } => return Err(Trouble::Throw("java/lang/NullPointerException", None)),
            Crypto::ReadsAt if o[2] > o[1] => Bytes::At { from: (o[0] + o[1]) as u64, count: (o[2] - o[1]) as u32 },
            _ => return Ok(Request::Own),
        }))
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, input: Vec<u8>) -> Result<Next, Trouble> {
        let o = slots.split_off(slots.len() - self.operands());
        let order = jvm.byte_order();
        if let Crypto::Named = self {
            let name = String::from_utf16_lossy(&units_in(order, &input));
            slots.push(KINDS.iter().position(|k| k.0 == name).map_or(-1, |i| i as i64 + 1));
            return Ok(Next::Nothing);
        }
        let all = &mut jvm.crypto;
        let gone = || crate::guest::Stop(format!("{self:?} of what BoringSSL has freed on Android"));
        let kind = |n: i64| KINDS[n as usize - 1].1;
        let number = |all: &Objects, n: i64| all.numbers.get(&n).cloned().ok_or_else(gone);
        match self {
            Crypto::Named => {}
            Crypto::New | Crypto::NewNumber => {
                all.last += 1;
                match self {
                    Crypto::New => drop(all.sums.insert(all.last, Sums::default())),
                    _ => drop(all.numbers.insert(all.last, (false, vec![]))),
                }
                slots.push(all.last);
            }
            Crypto::Frees => {
                all.sums.remove(&o[0]).and_then(|s| s.with).map(|n| all.things.remove(&n));
                all.numbers.remove(&o[0]);
                all.things.remove(&o[0]);
            }
            Crypto::Size => slots.push(KINDS[o[0] as usize - 1].2 as i64),
            Crypto::Begins => {
                let inner = (o[1] != 0).then(|| Sum::new(kind(o[1])));
                let with = all.sums.get(&o[0]).and_then(|s| s.with);
                // None for the sum: all of it goes.
                with.filter(|_| o[1] == 0).map(|n| all.things.remove(&n));
                all.sums.insert(o[0], Sums { inner, with: with.filter(|_| o[1] != 0), ..Sums::default() });
            }
            Crypto::Reads { .. } if o[0] == 0 => slots.push(0),
            Crypto::Reads { .. } | Crypto::ReadsAt => slots.push(all.adds(Thing::Bytes(input))),
            Crypto::Text => {
                slots.push(all.adds(Thing::Bytes(as_c_has_it(&units_in(order, &input)))));
            }
            Crypto::Does(does) => slots.extend(does.goes(all, &o)?),
            Crypto::Hands => {
                let bytes = all.bytes(o[0]);
                return jvm.hands_bytes(slots, bytes);
            }
            // Nothing to write, but this to give back.
            Crypto::Writes | Crypto::WritesAt if o[0] <= 0 => slots.push(o[0]),
            Crypto::Writes | Crypto::WritesAt => {
                let bytes = all.bytes(o[0]).ok_or_else(gone)?;
                slots.push(bytes.len() as i64);
                if bytes.is_empty() {
                    return Ok(Next::Nothing);
                }
                let at = match self {
                    Crypto::Writes => jvm.bytes_at(o[1], o[2], bytes.len() as i64)?,
                    _ => (o[1] + o[2]) as u64,
                };
                return Ok(Next::Store(at, bytes));
            }
            Crypto::BeginsWithKey => {
                let (inner, outer) = with_key(kind(o[1]), &input);
                let (begun, inner, outer) = (Some((inner.clone(), outer.clone())), Some(inner), Some(outer));
                all.sums.insert(o[0], Sums { inner, outer, begun, with: None });
            }
            Crypto::BeginsAnew => {
                let sums = all.sums.get_mut(&o[0]).ok_or_else(gone)?;
                let (inner, outer) = sums.begun.clone().ok_or_else(gone)?;
                (sums.inner, sums.outer) = (Some(inner), Some(outer));
            }
            Crypto::Adds => {
                all.sums.get_mut(&o[0]).and_then(|s| s.inner.as_mut()).ok_or_else(gone)?.adds(&input);
            }
            Crypto::Copies => {
                let mut from = all.sums.get(&o[1]).cloned().ok_or_else(gone)?;
                let with = from.with.and_then(|n| all.things.get(&n).cloned());
                from.with = with.map(|w| all.adds(w));
                let old = all.sums.insert(o[0], from);
                old.and_then(|s| s.with).map(|n| all.things.remove(&n));
            }
            Crypto::Ends => {
                let sum = all.sums.get_mut(&o[0]).and_then(|s| s.inner.take()).ok_or_else(gone)?.ends();
                slots.push(sum.len() as i64);
                return Ok(Next::Store(jvm.bytes_at(o[1], o[2], sum.len() as i64)?, sum));
            }
            Crypto::EndsWithKey => {
                let sums = all.sums.get_mut(&o[0]).ok_or_else(gone)?;
                let (inner, mut outer) = sums.inner.take().zip(sums.outer.take()).ok_or_else(gone)?;
                outer.adds(&inner.ends());
                return jvm.hands_bytes(slots, Some(outer.ends()));
            }
            Crypto::Sets => {
                let limbs = trimmed(input.chunks_exact(4).map(|b| order.number(b) as u32).collect());
                all.numbers.insert(o[0], (o[3] != 0 && !limbs.is_empty(), limbs));
            }
            Crypto::Tells => {
                let limbs = number(all, o[0])?.1;
                let at = jvm.make_array(jvm.class_names["[I"], limbs.len() as u32);
                slots.push(at);
                let bytes = limbs.iter().flat_map(|n| order.bytes(*n as i64, 4)).collect();
                return Ok(Next::Store(at as u64 + jvm.first(Element::Int), bytes));
            }
            Crypto::AsArray(_) if o[0] == 0 => slots.push(0),
            Crypto::AsArray(kind) => {
                let n = match all.things.remove(&o[0]) {
                    Some(Thing::Numbers(n)) => n,
                    Some(Thing::Bytes(b)) => b.chunks_exact(2).map(|u| (u[0] as i64) << 8 | u[1] as i64).collect(),
                    _ => unreachable!("made just before"),
                };
                let (class, size) = match kind {
                    Element::Wide => ("[J", 8),
                    Element::Int => ("[I", 4),
                    Element::Char => ("[C", 2),
                    _ => ("[Z", 1),
                };
                let at = jvm.make_array(jvm.class_names[class], n.len() as u32);
                slots.push(at);
                if n.is_empty() {
                    return Ok(Next::Nothing);
                }
                let bytes = n.iter().flat_map(|n| order.bytes(*n, size)).collect();
                return Ok(Next::Store(at as u64 + jvm.first(kind), bytes));
            }
            Crypto::Times => {
                let (a, b) = (number(all, o[1])?, number(all, o[2])?);
                let limbs = product(&a.1, &b.1);
                all.numbers.insert(o[0], (a.0 != b.0 && !limbs.is_empty(), limbs));
            }
            Crypto::Divided => {
                let (a, b) = (number(all, o[2])?, number(all, o[3])?);
                let Some((times, left)) = divided(&a.1, &b.1) else {
                    return Err(Trouble::Throw(WRONG, Some("BigInteger division by zero".into())));
                };
                all.numbers.insert(o[0], (a.0 != b.0 && !times.is_empty(), times));
                all.numbers.insert(o[1], (a.0 && !left.is_empty(), left));
            }
            Crypto::Power => {
                let (of, to, by) = (number(all, o[1])?, number(all, o[2])?, number(all, o[3])?);
                if of.0 || to.0 || by.0 {
                    let says = "a power with a number below 0 in BoringSSL on Android";
                    return Err(crate::guest::Stop(says.into()).into());
                }
                let Some(left) = power(&of.1, &to.1, &by.1) else {
                    return Err(Trouble::Throw(WRONG, Some("BigInteger division by zero".into())));
                };
                all.numbers.insert(o[0], (false, left));
            }
        }
        Ok(Next::Nothing)
    }
}

#[cfg(test)]
mod tests {
    /// From RFC 7914.
    #[test]
    fn scrypt_is_that_of_the_standard() {
        let all = super::scrypt(b"", b"", 16, 1, 1, 64).ok().unwrap();
        let hex: String = all.iter().map(|b| format!("{b:02x}")).collect();
        assert!(hex.starts_with("77d6576238657b203b19ca42c18a0497f16b4844e3074ae8dfdffa3fede21442"), "{hex}");
    }
}
