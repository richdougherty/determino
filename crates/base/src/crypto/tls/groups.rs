//! The groups in which both agree on a secret.

use super::errors::Told;
use super::told;
use crate::crypto::big::{to_bytes, Limbs};
use crate::crypto::curves::{self, Curve};
use crate::crypto::digests::Stream;
use crate::crypto::mlkem;
use serde::{Deserialize, Serialize};

pub const P_256: u16 = 23;
const P_384: u16 = 24;
const P_521: u16 = 25;
pub const X25519: u16 = 29;
pub const X25519_KYBER: u16 = 0x6399;
const X25519_ML_KEM: u16 = 0x11ec;
const ML_KEM_1024: u16 = 0x0202;

/// By number: the library's number for the name, its name, and the curve's name.
const GROUPS: [(u16, i64, &str, &str); 7] = [
    (P_256, 415, "P-256", "prime256v1"),
    (P_384, 715, "P-384", "secp384r1"),
    (P_521, 716, "P-521", "secp521r1"),
    (X25519, 948, "X25519", "x25519"),
    (X25519_KYBER, 964, "X25519Kyber768Draft00", ""),
    (X25519_ML_KEM, 965, "X25519MLKEM768", ""),
    (ML_KEM_1024, 966, "MLKEM1024", ""),
];

pub const DEFAULT: [u16; 4] = [X25519_ML_KEM, X25519, P_256, P_384];

pub fn by_name_number(number: i64) -> Option<u16> {
    GROUPS.iter().find(|g| g.1 == number).map(|g| g.0)
}

pub fn of_curve(curve: &Curve) -> Option<u16> {
    GROUPS[..3].iter().find(|g| Curve::named(g.3).as_ref() == Some(curve)).map(|g| g.0)
}

pub fn name(group: u16) -> Option<&'static str> {
    GROUPS.iter().find(|g| g.0 == group).map(|g| g.2)
}

/// Whether one that could break the others can't break it.
pub fn is_post_quantum(group: u16) -> bool {
    matches!(group, X25519_KYBER | X25519_ML_KEM | ML_KEM_1024)
}

/// What one side keeps until it has the other's.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Share {
    Ec(u16, Limbs),
    X25519([u8; 32]),
    /// The seed of ML-KEM-768's key beside it.
    Both(Vec<u8>, [u8; 32]),
    MlKem(Vec<u8>),
}

fn curve_of(group: u16) -> Curve {
    Curve::named(GROUPS.iter().find(|g| g.0 == group).expect("a curve").3).expect("a curve")
}

fn drawn32(random: &mut Stream) -> [u8; 32] {
    random.takes(32).try_into().expect("32")
}

const SENT: usize = 1088;
const PUBLIC: usize = 1184;

impl Share {
    /// What is kept, and what is sent.
    pub fn new(group: u16, random: &mut Stream) -> (Share, Vec<u8>) {
        match group {
            X25519 => {
                let key = drawn32(random);
                (Share::X25519(key), curves::x25519_public(&key).to_vec())
            }
            X25519_ML_KEM => {
                let (seed, key) = (random.takes(64), drawn32(random));
                let sent = [mlkem::public(3, &seed), curves::x25519_public(&key).to_vec()].concat();
                (Share::Both(seed, key), sent)
            }
            ML_KEM_1024 => {
                let seed = random.takes(64);
                let sent = mlkem::public(4, &seed);
                (Share::MlKem(seed), sent)
            }
            _ => {
                let curve = curve_of(group);
                let key = curve.drawn(random);
                let sent = curve.written(&curve.generated(&key).expect("below the order"));
                (Share::Ec(group, key), sent)
            }
        }
    }

    pub fn group(&self) -> u16 {
        match self {
            Share::Ec(group, _) => *group,
            Share::X25519(_) => X25519,
            Share::Both(..) => X25519_ML_KEM,
            Share::MlKem(_) => ML_KEM_1024,
        }
    }

    /// The secret, by what the other side sent.
    pub fn opens(&self, sent: &[u8]) -> Result<Vec<u8>, Told> {
        let of_x = |key: &[u8; 32], sent: &[u8]| sent.try_into().ok().and_then(|s| curves::x25519(key, s));
        match self {
            Share::Ec(group, key) => {
                let curve = curve_of(*group);
                let point = Some(sent).filter(|s| s.first() == Some(&4)).and_then(|s| curve.read(s));
                let point = point.ok_or_else(|| told!("BAD_ECPOINT", "ssl_key_share", 96))?;
                let (x, _) = curve.multiplied(key, &Some(point)).expect("a key below the order");
                Ok(to_bytes(&x, curve.size()).expect("below p"))
            }
            Share::X25519(key) => {
                let secret = of_x(key, sent).ok_or_else(|| told!("BAD_ECPOINT", "ssl_key_share", 172))?;
                Ok(secret.to_vec())
            }
            Share::Both(seed, key) => {
                let bad = || told!("BAD_ECPOINT", "ssl_key_share", 365);
                let (first, last) = Some(sent).filter(|s| s.len() == SENT + 32).ok_or_else(bad)?.split_at(SENT);
                let other = of_x(key, last).ok_or_else(bad)?;
                Ok([mlkem::opens(3, seed, first), other.to_vec()].concat())
            }
            Share::MlKem(seed) => {
                if sent.len() != mlkem::sent_size(4) {
                    return Err(told!("BAD_ECPOINT", "ssl_key_share", 427));
                }
                Ok(mlkem::opens(4, seed, sent))
            }
        }
    }

    /// The server's part: what is sent for the client's, and the secret.
    pub fn answers(group: u16, other: &[u8], random: &mut Stream) -> Result<(Vec<u8>, Vec<u8>), Told> {
        match group {
            X25519_ML_KEM => {
                let bad = || told!("BAD_ECPOINT", "ssl_key_share", 330);
                let key = drawn32(random);
                let (first, last) = Some(other).filter(|s| s.len() == PUBLIC + 32).ok_or_else(bad)?.split_at(PUBLIC);
                let with = curves::x25519(&key, last.try_into().expect("32"));
                let with = with.filter(|_| mlkem::is_public(3, first)).ok_or_else(bad)?;
                let (secret, sent) = mlkem::agrees(3, first, &random.takes(32));
                let sent = [sent, curves::x25519_public(&key).to_vec()].concat();
                Ok((sent, [secret, with.to_vec()].concat()))
            }
            ML_KEM_1024 => {
                if !mlkem::is_public(4, other) {
                    return Err(told!("BAD_ECPOINT", "ssl_key_share", 399));
                }
                let (secret, sent) = mlkem::agrees(4, other, &random.takes(32));
                Ok((sent, secret))
            }
            _ => {
                let (share, sent) = Share::new(group, random);
                Ok((sent, share.opens(other)?))
            }
        }
    }
}
