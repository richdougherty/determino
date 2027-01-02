//! Keys that sign a handshake, and the ways they do.

use super::errors::{Errors, Told};
use super::{told, TLS_1_2, TLS_1_3};
use crate::crypto::big::{bits, compared, from_bytes, Limbs};
use crate::crypto::curves::{self, Curve};
use crate::crypto::der::{self, Reader, BITS, NAME, NULL, SEQUENCE};
use crate::crypto::digests::{Kind, Stream};
use crate::crypto::mldsa::{self, Set};
use crate::crypto::rsa::{self, with_kind, Padding};
use serde::{Deserialize, Serialize};

/// The library's numbers for kinds of keys.
pub const RSA: i64 = 6;
pub const EC: i64 = 408;
pub const ED25519: i64 = 949;
pub const ML_DSA: i64 = 967;

/// What a certificate tells.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Public {
    Rsa(rsa::Key),
    Ec(Curve, (Limbs, Limbs)),
    Ed25519([u8; 32]),
    /// By the number in its name.
    MlDsa(usize, Vec<u8>),
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Private {
    Rsa(rsa::Key),
    Ec(Curve, Limbs),
    Ed25519([u8; 32]),
    MlDsa(usize, [u8; 32]),
    /// One that isn't here, by a number: another has to sign or decipher with it. Which kind, and the curve or how many bytes.
    ElsewhereRsa(i64, usize),
    ElsewhereEc(i64, Curve),
}

struct Way {
    number: u16,
    key: i64,
    /// The one group of the key that it goes with in TLS 1.3.
    curve: &'static str,
    digest: Option<Kind>,
    is_pss: bool,
    /// Whether TLS 1.2 has it, and 1.3.
    versions: (bool, bool),
}

pub const MD5_AND_SHA1: u16 = 0xff01;
pub const ECDSA_SHA1: u16 = 0x0203;
pub const RSA_SHA1: u16 = 0x0201;
/// In TLS 1.3, and only by clients.
const RSA_SHA256_OF_CLIENTS: u16 = 0x0420;

const fn way(number: u16, key: i64, curve: &'static str, digest: Option<Kind>, versions: (bool, bool)) -> Way {
    Way { number, key, curve, digest, is_pss: number >> 8 == 8 && key == RSA, versions }
}

const BOTH: (bool, bool) = (true, true);
const OLD: (bool, bool) = (true, false);
const NEW: (bool, bool) = (false, true);

const WAYS: [Way; 17] = [
    way(MD5_AND_SHA1, RSA, "", None, OLD),
    way(RSA_SHA1, RSA, "", Some(Kind::Sha1), OLD),
    way(0x0401, RSA, "", Some(Kind::Sha256), OLD),
    way(0x0501, RSA, "", Some(Kind::Sha384), OLD),
    way(0x0601, RSA, "", Some(Kind::Sha512), OLD),
    way(RSA_SHA256_OF_CLIENTS, RSA, "", Some(Kind::Sha256), NEW),
    way(0x0804, RSA, "", Some(Kind::Sha256), BOTH),
    way(0x0805, RSA, "", Some(Kind::Sha384), BOTH),
    way(0x0806, RSA, "", Some(Kind::Sha512), BOTH),
    way(ECDSA_SHA1, EC, "", Some(Kind::Sha1), OLD),
    way(0x0403, EC, "prime256v1", Some(Kind::Sha256), BOTH),
    way(0x0503, EC, "secp384r1", Some(Kind::Sha384), BOTH),
    way(0x0603, EC, "secp521r1", Some(Kind::Sha512), BOTH),
    way(0x0807, ED25519, "", None, BOTH),
    way(0x0904, ML_DSA, "", None, NEW),
    way(0x0905, ML_DSA + 1, "", None, NEW),
    way(0x0906, ML_DSA + 2, "", None, NEW),
];

/// Those that one takes, in the order that it says so, and those that it signs by, best first.
pub const TAKEN: [u16; 9] = [0x0403, 0x0804, 0x0401, 0x0503, 0x0805, 0x0501, 0x0806, 0x0601, 0x0201];
pub const SIGNED: [u16; 15] = [
    0x0904, 0x0905, 0x0906, 0x0807, 0x0403, 0x0804, 0x0401, 0x0503, 0x0805, 0x0501, 0x0603, 0x0806, 0x0601, 0x0203,
    0x0201,
];

/// The kind of key that one goes with, or 0.
pub fn key_type(number: u16) -> i64 {
    WAYS.iter().find(|w| w.number == number).map_or(0, |w| w.key)
}

/// What another has to do with a key that isn't here.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Elsewhere {
    pub key: i64,
    pub text: Vec<u8>,
    /// For RSA: whether the text is already padded.
    pub is_padded: bool,
}

pub enum Signed {
    Here(Vec<u8>),
    Elsewhere(Elsewhere),
}

fn place_of(set: usize) -> i64 {
    mldsa::SETS.iter().position(|s| s.0 == set).expect("one of them") as i64
}

fn of(part: (u32, &str), reason: (u32, &str), file: &str, line: u32) -> Told {
    Told::of(part, reason, file, line)
}

const EVP: (u32, &str) = (6, "public key routines");

/// What the library tells of an RSA signature that isn't right, the innermost first.
fn of_rsa(wrong: &str, is_pss: bool) -> Vec<Told> {
    const RSA: (u32, &str) = (4, "RSA routines");
    const PADDING: &str = "fipsmodule/rsa/padding.cc.inc";
    const RAW: &str = "fipsmodule/rsa/rsa_impl.cc.inc";
    let places = [
        ("DATA_LEN_NOT_EQUAL_TO_MOD_LEN", 112, RAW, 307),
        ("DATA_TOO_LARGE_FOR_MODULUS", 115, RAW, 340),
        ("BLOCK_TYPE_IS_NOT_01", 107, PADDING, 67),
        ("BAD_FIXED_HEADER_DECRYPT", 102, PADDING, 79),
        ("NULL_BEFORE_BLOCK_MISSING", 131, PADDING, 85),
        ("BAD_PAD_BYTE_COUNT", 103, PADDING, 90),
        ("FIRST_OCTET_INVALID", 122, PADDING, 198),
        ("DATA_TOO_LARGE", 113, PADDING, 207),
        ("LAST_OCTET_INVALID", 127, PADDING, 211),
        ("SLEN_RECOVERY_FAILED", 139, PADDING, 237),
        ("SLEN_CHECK_FAILED", 138, PADDING, 243),
    ];
    let (reason, number, file, line) = match places.iter().find(|p| p.0 == wrong) {
        Some(place) => *place,
        None if is_pss => ("BAD_SIGNATURE", 105, PADDING, 255),
        None => ("BAD_SIGNATURE", 105, "fipsmodule/rsa/rsa.cc.inc", 657),
    };
    let mut all = vec![of(RSA, (number, reason), file, line)];
    if !is_pss && file == PADDING {
        all.push(of(RSA, (136, "PADDING_CHECK_FAILED"), RAW, 371));
    }
    all
}

/// The same of one by a curve: nothing if it is right.
fn of_ec(curve: &Curve, point: &(Limbs, Limbs), digest: &[u8], signature: &[u8]) -> Vec<Told> {
    const ASN1: &str = "ecdsa/ecdsa_asn1.cc";
    let bad = |file, line| of((26, "ECDSA routines"), (100, "BAD_SIGNATURE"), file, line);
    let mut all = Reader(signature);
    let read = match all.takes(SEQUENCE) {
        None => Err(None),
        Some(mut both) => {
            let mut next = || both.number_or_why().map_err(Some);
            next().and_then(|r| Ok((r, next()?))).and_then(|all| both.is_done().then_some(all).ok_or(None))
        }
    };
    let (r, s) = match read {
        Ok(both) if all.is_done() => both,
        Ok(_) => return vec![bad(ASN1, 264)],
        Err(why) => {
            return why.map(of_number).into_iter().chain([bad(ASN1, 252), bad(ASN1, 264)]).collect();
        }
    };
    let size = bits(&curve.order).div_ceil(8);
    let fits = |n: &Limbs| bits(n).div_ceil(8) <= size;
    let is_less = |n: &Limbs| bits(n) != 0 && compared(n, &curve.order).is_lt();
    if !fits(&r) || !fits(&s) {
        vec![bad(ASN1, 70)]
    } else if !is_less(&r) || !is_less(&s) {
        vec![bad("fipsmodule/ecdsa/ecdsa.cc.inc", 79)]
    } else if !curve.verifies(point, digest, &(r, s)) {
        vec![bad("fipsmodule/ecdsa/ecdsa.cc.inc", 105)]
    } else {
        vec![]
    }
}

/// What the library tells of an RSA key that can't be read.
fn of_rsa_key(held: &[u8], (part, why): (&str, &'static str)) -> Vec<Told> {
    const RSA: (u32, &str) = (4, "RSA routines");
    const ASN1: &str = "rsa/rsa_asn1.cc";
    let checks = [
        ("MODULUS_TOO_LARGE", 128, 52),
        ("KEY_SIZE_TOO_SMALL", 126, 57),
        ("BAD_RSA_PARAMETERS", 104, 64),
        ("BAD_E_VALUE", 101, 96),
    ];
    let bad = |line| of(RSA, (100, "BAD_ENCODING"), ASN1, line);
    let mut all = match checks.iter().find(|c| c.0 == why) {
        Some((why, number, line)) => {
            // Exponents of 1 and even ones are found before those that are too long.
            let exponent = || {
                let mut r = Reader(held).takes(SEQUENCE)?;
                r.number()?;
                r.number()
            };
            let is_odd = |e: &Limbs| bits(e) > 1 && e[0] & 1 == 1;
            let line = if *line == 96 && !exponent().is_some_and(|e| is_odd(&e)) { 75 } else { *line };
            let found = of(RSA, (*number, *why), "fipsmodule/rsa/rsa_impl.cc.inc", line);
            vec![found, of(RSA, (104, "BAD_RSA_PARAMETERS"), ASN1, 72)]
        }
        None if part == "BN" => vec![of_number(why), bad(66)],
        // All was right, but something stands behind it.
        None if is_rsa_key(held) => vec![],
        None => vec![bad(66)],
    };
    all.extend([bad(85), of(EVP, (102, "DECODE_ERROR"), "evp/p_rsa.cc", 84)]);
    all
}

fn is_rsa_key(held: &[u8]) -> bool {
    let first = Reader(held).any().map(|one| one.2);
    first.is_some_and(|one| rsa::Key::read(one, false).is_some())
}

fn of_number(why: &'static str) -> Told {
    let (number, line) = if why == "BAD_ENCODING" { (117, 26) } else { (109, 31) };
    of((3, "bignum routines"), (number, why), "bn/bn_asn1.cc", line)
}

/// Why this is no point of the curve.
pub fn of_point(curve: &Curve, held: &[u8]) -> Told {
    const OCT: &str = "fipsmodule/ec/oct.cc.inc";
    let size = curve.size();
    let is_less = |n: &[u8]| compared(&from_bytes(n), &curve.p).is_lt();
    let (reason, file, line) = match held.first() {
        None => ((100, "BUFFER_TOO_SMALL"), OCT, 91),
        Some(4) if held.len() != 1 + 2 * size => ((109, "INVALID_ENCODING"), OCT, 73),
        Some(4) if !held[1..].chunks(size).all(is_less) => ((128, "DECODE_ERROR"), "fipsmodule/ec/felem.cc.inc", 73),
        Some(4) => ((120, "POINT_IS_NOT_ON_CURVE"), "fipsmodule/ec/ec.cc.inc", 562),
        Some(2 | 3) if held.len() == 1 + size && !is_less(&held[1..]) => ((109, "INVALID_ENCODING"), OCT, 137),
        Some(2 | 3) if held.len() == 1 + size => ((107, "INVALID_COMPRESSED_POINT"), OCT, 270),
        Some(_) => ((109, "INVALID_ENCODING"), OCT, 113),
    };
    of((15, "elliptic curve routines"), reason, file, line)
}

impl Public {
    /// From SubjectPublicKeyInfo.
    pub fn read(bytes: &[u8]) -> Result<Public, Vec<Told>> {
        let bad = |file: &str, line| vec![of(EVP, (102, "DECODE_ERROR"), file, line)];
        let plain = || bad("evp/evp_asn1.cc", 48);
        let mut all = Reader(bytes);
        let mut info = all.takes(SEQUENCE).ok_or_else(plain)?;
        let mut which = info.takes(SEQUENCE).ok_or_else(plain)?;
        let name = which.takes(NAME).ok_or_else(plain)?.0;
        let held = info.takes(BITS).filter(|_| info.is_done() && all.is_done()).ok_or_else(plain)?.0;
        let is = |numbers: &[u32]| der::name(numbers)[2..] == *name;
        let inner = || held.strip_prefix(&[0]).ok_or_else(|| bad("evp/evp_asn1.cc", 67));
        if is(&[1, 2, 840, 113549, 1, 1, 1]) {
            let held = inner()?;
            which.takes(NULL).filter(|n| n.is_done() && which.is_done()).ok_or_else(|| bad("evp/p_rsa.cc", 78))?;
            return rsa::Key::read_or_why(held, false).map(Public::Rsa).map_err(|why| of_rsa_key(held, why));
        }
        if is(&[1, 2, 840, 10045, 2, 1]) {
            let held = inner()?;
            let unnamed = || of((15, "elliptic curve routines"), (128, "DECODE_ERROR"), "ec/ec_asn1.cc", 330);
            let named = which.takes(NAME).ok_or_else(|| [vec![unnamed()], bad("evp/p_ec.cc", 91)].concat())?;
            if let Some(curve) = Curve::by_oid(named.0).filter(|c| super::groups::of_curve(c).is_some()) {
                if !which.is_done() {
                    return Err(bad("evp/p_ec.cc", 95));
                }
                let point = curve.read(held).ok_or_else(|| vec![of_point(&curve, held)])?;
                return Ok(Public::Ec(curve, point));
            }
        } else if is(&[1, 3, 101, 112]) {
            let key = inner()?;
            if !which.is_done() {
                return Err(bad("evp/p_ed25519.cc", 136));
            }
            return key.try_into().map(Public::Ed25519).map_err(|_| bad("evp/p_ed25519.cc", 72));
        } else if let Some(set) = (17..20).find(|n| is(&[2, 16, 840, 1, 101, 3, 4, 3, *n])) {
            let set = mldsa::SETS[set as usize - 17].0;
            let key = Some(inner()?).filter(|k| which.is_done() && k.len() == Set::by_number(set).public_size());
            return key.map(|k| Public::MlDsa(set, k.to_vec())).ok_or_else(|| bad("evp/p_mldsa.cc", 257));
        }
        Err(vec![of(EVP, (128, "UNSUPPORTED_ALGORITHM"), "evp/evp_asn1.cc", 82)])
    }

    pub fn number(&self) -> i64 {
        match self {
            Public::Rsa(_) => RSA,
            Public::Ec(..) => EC,
            Public::Ed25519(_) => ED25519,
            Public::MlDsa(set, _) => ML_DSA + place_of(*set),
        }
    }

    fn size(&self) -> usize {
        match self {
            Public::Rsa(k) => k.size(),
            Public::Ec(..) | Public::Ed25519(_) | Public::MlDsa(..) => usize::MAX,
        }
    }

    pub fn curve(&self) -> Option<&Curve> {
        match self {
            Public::Ec(curve, _) => Some(curve),
            Public::Rsa(_) | Public::Ed25519(_) | Public::MlDsa(..) => None,
        }
    }

    pub fn has_way(&self, number: u16, version: u16, by_client: bool) -> bool {
        goes(number, version, by_client, self.number(), self.size(), self.curve()).is_some()
    }

    /// Whether these two belong together; what isn't here is believed.
    pub fn goes_with(&self, other: &Private) -> bool {
        match (self, other) {
            (_, Private::ElsewhereRsa(..) | Private::ElsewhereEc(..)) => true,
            (Public::Rsa(a), Private::Rsa(b)) => a.n == b.n && a.e == b.e,
            (Public::Ec(a, point), Private::Ec(b, n)) => a == b && b.generated(n).as_ref() == Some(point),
            (Public::Ed25519(a), Private::Ed25519(b)) => *a == curves::ed25519_public(b),
            (Public::MlDsa(a, key), Private::MlDsa(b, seed)) => a == b && *key == Set::by_number(*a).public(seed),
            _ => false,
        }
    }

    /// Whether it says what it should, by this way.
    pub fn verifies(
        &self,
        number: u16,
        version: u16,
        by_client: bool,
        text: &[u8],
        signature: &[u8],
        errors: &mut Errors,
    ) -> bool {
        let Some(way) = goes(number, version, by_client, self.number(), self.size(), self.curve()) else {
            errors.adds(told!("WRONG_SIGNATURE_TYPE", "ssl_privkey", 203));
            return false;
        };
        let digest = way.digest.map_or(vec![], |k| k.of(text));
        let wrong: Vec<Told> = match self {
            Public::Rsa(k) => {
                let found = match way.digest {
                    Some(kind) if way.is_pss => k.verified_pss(&digest, [kind; 2], -1, signature),
                    Some(kind) => k.verified(kind, &digest, signature),
                    None => k
                        .verifies_raw(signature, Padding::Pkcs1)
                        .and_then(|held| (held == super::keys::sum(None, text)).then_some(()).ok_or("BAD_SIGNATURE")),
                };
                found.err().map_or(vec![], |e| of_rsa(e, way.is_pss))
            }
            Public::Ec(curve, point) => of_ec(curve, point, &digest, signature),
            Public::Ed25519(k) => (!curves::ed25519_verifies(k, text, signature))
                .then(|| of(EVP, (131, "INVALID_SIGNATURE"), "evp/p_ed25519.cc", 327))
                .into_iter()
                .collect(),
            Public::MlDsa(set, k) => (!Set::by_number(*set).verifies(k, text, &[], signature))
                .then(|| of(EVP, (131, "INVALID_SIGNATURE"), "evp/p_mldsa.cc", 441))
                .into_iter()
                .collect(),
        };
        let is_right = wrong.is_empty();
        wrong.into_iter().for_each(|w| errors.adds(w));
        is_right
    }
}

/// The way, if it is one for such a key in this version.
fn goes(
    number: u16,
    version: u16,
    by_client: bool,
    key: i64,
    size: usize,
    curve: Option<&Curve>,
) -> Option<&'static Way> {
    let way = WAYS.iter().find(|w| w.number == number && w.key == key)?;
    let has_room = !way.is_pss || size >= 2 * way.digest.expect("one").size() + 2;
    let is_old = matches!(number, MD5_AND_SHA1 | ECDSA_SHA1);
    let is_for = match version {
        _ if version < TLS_1_2 => is_old,
        _ if number == MD5_AND_SHA1 => false,
        TLS_1_3.. => {
            let is_its = key != EC || !way.curve.is_empty() && Curve::named(way.curve).as_ref() == curve;
            way.versions.1 && is_its && (by_client || number != RSA_SHA256_OF_CLIENTS)
        }
        _ => way.versions.0,
    };
    (has_room && is_for).then_some(way)
}

impl Private {
    pub fn number(&self) -> i64 {
        match self {
            Private::Rsa(_) | Private::ElsewhereRsa(..) => RSA,
            Private::Ec(..) | Private::ElsewhereEc(..) => EC,
            Private::Ed25519(_) => ED25519,
            Private::MlDsa(set, _) => ML_DSA + place_of(*set),
        }
    }

    pub fn size(&self) -> usize {
        match self {
            Private::Rsa(k) => k.size(),
            Private::ElsewhereRsa(_, size) => *size,
            Private::Ec(..) | Private::Ed25519(_) | Private::MlDsa(..) | Private::ElsewhereEc(..) => usize::MAX,
        }
    }

    pub fn curve(&self) -> Option<&Curve> {
        match self {
            Private::Ec(curve, _) | Private::ElsewhereEc(_, curve) => Some(curve),
            Private::Rsa(_) | Private::Ed25519(_) | Private::MlDsa(..) | Private::ElsewhereRsa(..) => None,
        }
    }

    /// By a way that it has.
    pub fn signs(&self, number: u16, text: &[u8], random: &mut Stream) -> Result<Signed, Told> {
        let way = WAYS.iter().find(|w| w.number == number).expect("a way that it has");
        let digest = way.digest.map_or_else(|| super::keys::sum(None, text), |k| k.of(text));
        let wrong = |e: &str| of((4, "RSA routines"), (118, e), "fipsmodule/rsa/padding.cc.inc", 43);
        let elsewhere = |key, text, is_padded| Ok(Signed::Elsewhere(Elsewhere { key, text, is_padded }));
        let held = || way.digest.map_or_else(|| digest.clone(), |k| with_kind(k, &digest));
        let made = match self {
            Private::Rsa(k) => match way.digest {
                Some(kind) if way.is_pss => k.signs_pss(&digest, [kind; 2], -1, random).map_err(wrong)?,
                _ => k.signs_raw(&held(), Padding::Pkcs1).map_err(wrong)?,
            },
            Private::ElsewhereRsa(key, size) => {
                let Some(kind) = way.digest.filter(|_| way.is_pss) else { return elsewhere(*key, held(), false) };
                // Only how long the number is matters to the padding.
                let n = crate::crypto::big::from_bytes(&vec![0xff; *size]);
                let only_size = rsa::Key { n, ..Default::default() };
                let text = only_size.padded_pss(&digest, [kind; 2], -1, random).map_err(wrong)?;
                return elsewhere(*key, text, true);
            }
            Private::Ec(curve, key) => loop {
                if let Some(made) = curve.signs(key, &digest, &curve.drawn(random)) {
                    break curves::signature(&made);
                }
            },
            Private::ElsewhereEc(key, _) => return elsewhere(*key, digest, false),
            Private::Ed25519(seed) => curves::ed25519_signs(seed, &curves::ed25519_public(seed), text),
            Private::MlDsa(set, seed) => Set::by_number(*set).signs(seed, text, &[], &random.takes(32)),
        };
        Ok(Signed::Here(made))
    }
}
