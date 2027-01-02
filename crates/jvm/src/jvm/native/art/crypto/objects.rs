//! What the library has in its own memory, by the numbers that Java's code knows them by.

use super::asn1::Writer;
use super::ciphers::Cipher;
use super::keys::{Context, ForJava, Key};
use super::tls::Running;
use super::x509::{Paper, Stream};
use crate::jvm::Trouble;
use determino_base::crypto::big::Limbs;
use determino_base::crypto::curves::{Curve, Point};
use determino_base::crypto::digests::Sum;
use determino_base::crypto::hpke::Side;
use determino_base::crypto::tls::Tls;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) enum Thing {
    Bytes(Vec<u8>),
    Key(Key),
    Curve(Curve),
    Point(Curve, Point),
    Context(Context),
    /// What is left to read of ASN.1, and what is written of it.
    Reads(Vec<u8>),
    Writes(Writer),
    /// Arrays that are given back together.
    Parts(Vec<Option<Vec<u8>>>),
    Cipher(Cipher),
    /// The key, and what there was since.
    Cmac(Vec<u8>, Vec<u8>),
    Numbers(Vec<i64>),
    Paper(Paper),
    /// As it is written.
    Extension(Vec<u8>),
    /// Its kind and its text.
    Time(u8, Vec<u8>),
    Stream(Stream),
    ForJava(ForJava),
    /// One of HPKE, and what is to be sent to the other.
    Side(Side, Vec<u8>),
    /// Keys that servers would open hidden hellos with, none yet, and by how many it is held.
    Openers(u32),
    /// A call on a connection.
    Running(Box<Running>),
}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Sums {
    pub(super) inner: Option<Sum>,
    /// With a key: what the inner sum goes into.
    pub(super) outer: Option<Sum>,
    /// Both of one with a key, before the first byte.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(super) begun: Option<(Sum, Sum)>,
    /// What signs or verifies with it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(super) with: Option<i64>,
}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Objects {
    pub(super) last: i64,
    pub(super) sums: BTreeMap<i64, Sums>,
    /// Whether it is below 0, and its size.
    pub(super) numbers: BTreeMap<i64, (bool, Limbs)>,
    pub(super) things: BTreeMap<i64, Thing>,
    /// The connections, with numbers among the others.
    #[serde(default)]
    pub(super) tls: Tls,
}

impl Objects {
    pub(super) fn adds(&mut self, thing: Thing) -> i64 {
        self.last += 1;
        self.things.insert(self.last, thing);
        self.last
    }

    /// What was read for this one step. Nothing for 0, which stands for null.
    pub(super) fn bytes(&mut self, n: i64) -> Option<Vec<u8>> {
        match self.things.remove(&n) {
            Some(Thing::Bytes(b)) => Some(b),
            _ => None,
        }
    }

    pub(super) fn cipher(&mut self, n: i64) -> Result<&mut Cipher, Trouble> {
        match self.things.get_mut(&n) {
            Some(Thing::Cipher(c)) => Ok(c),
            _ => Err(crate::guest::Stop("a cipher that BoringSSL has freed on Android".into()).into()),
        }
    }

    pub(super) fn cmac(&mut self, n: i64) -> Result<(&mut Vec<u8>, &mut Vec<u8>), Trouble> {
        match self.things.get_mut(&n) {
            Some(Thing::Cmac(key, all)) => Ok((key, all)),
            _ => Err(crate::guest::Stop("a CMAC that BoringSSL has freed on Android".into()).into()),
        }
    }
}

/// These of them, or an error that names the array.
pub(super) fn part<'a>(all: &'a [u8], from: i64, count: i64, name: &str) -> Result<&'a [u8], Trouble> {
    let is_in = from >= 0 && count >= 0 && from + count <= all.len() as i64;
    let wrong = || Trouble::Throw("java/lang/ArrayIndexOutOfBoundsException", Some(name.into()));
    if is_in {
        Ok(&all[from as usize..(from + count) as usize])
    } else {
        Err(wrong())
    }
}

/// How many fit from there on.
pub(super) fn room(size: i64, from: i64, name: &str) -> Result<usize, Trouble> {
    let wrong = || Trouble::Throw("java/lang/ArrayIndexOutOfBoundsException", Some(name.into()));
    if (0..=size).contains(&from) {
        Ok((size - from) as usize)
    } else {
        Err(wrong())
    }
}
