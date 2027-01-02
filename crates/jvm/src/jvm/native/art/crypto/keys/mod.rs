//! The keys of BoringSSL behind Android's `java.security`: RSA, elliptic curves, X25519 and Ed25519, as its `EVP_PKEY`,
//! `EC_GROUP`, `EC_POINT` and `EVP_PKEY_CTX` go, and what signs, enciphers and agrees with them.
//!
//! Each method here is one of `NativeCrypto`'s, under its name. Its arguments come as they are, but that an array or a text is
//! a thing of bytes, or 0 for null, and an object of the library's its number, or -1 for null.

mod context;
mod dsa;
mod ec;
mod in_java;
mod key;
mod printed;

use super::errors::{gone, null, says, wrong, ARGUMENT, BAD_KEY, ELSE, KEY, PADDING, PARAMETER, PARSING};
use super::{part, room, Objects, Sums, Thing};
use crate::jvm::Trouble;
pub(super) use context::Context;
use context::{Way, NO_PADDING, OAEP, PKCS1};
use determino_base::crypto::big::{bits, compared, from_bytes, rest, sum, to_bytes, Limbs};
use determino_base::crypto::curves::{self, Curve, Point};
use determino_base::crypto::der::{Reader, NAME};
use determino_base::crypto::digests::{Kind, Stream, Sum, KINDS};
use determino_base::crypto::mldsa::Set;
use determino_base::crypto::rsa::{self, Padding};
pub(super) use ec::signature_size;
use ec::{point_of, secret_of, EcKey};
use in_java::Asked;
pub(super) use in_java::ForJava;
use key::{bytes32, ml_dsa, or_says, X25519};
pub(super) use key::{Key, DSA, EC, ED25519, ML_DSA, RSA};
use serde::{Deserialize, Serialize};

/// Named as in `NativeCrypto`.
#[allow(non_camel_case_types, clippy::upper_case_acronyms)]
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Keys {
    wrap_RSA_private_key_pkcs8,
    wrap_RSA_public_key_x509,
    unwrap_RSA_private_key_pkcs8,
    unwrap_RSA_public_key_x509,
    wrap_EC_private_key_pkcs8,
    wrap_EC_public_key_x509,
    unwrap_EC_private_key_pkcs8,
    unwrap_EC_public_key_x509,
    EVP_PKEY_new_RSA,
    getRSAPrivateKeyWrapper,
    getECPrivateKeyWrapper,
    EVP_PKEY_new_EC_KEY,
    EVP_PKEY_type,
    EVP_PKEY_print_public,
    EVP_PKEY_print_params,
    EVP_PKEY_cmp,
    EVP_marshal_private_key,
    EVP_marshal_public_key,
    EVP_parse_private_key,
    EVP_parse_public_key,
    EVP_PKEY_from_private_key_info,
    EVP_PKEY_from_subject_public_key_info,
    EVP_PKEY_from_raw_private_key,
    EVP_PKEY_from_raw_public_key,
    EVP_PKEY_get_raw_private_key,
    EVP_PKEY_get_raw_public_key,
    EVP_PKEY_from_private_seed,
    EVP_PKEY_get_private_seed,
    EVP_PKEY_CTX_set1_signature_context_string,
    EVP_raw_X25519_private_key,
    RSA_generate_key_ex,
    RSA_size,
    RSA_private_encrypt,
    RSA_public_decrypt,
    RSA_public_encrypt,
    RSA_private_decrypt,
    get_RSA_public_params,
    get_RSA_private_params,
    EC_GROUP_new_by_curve_name,
    EC_GROUP_new_arbitrary,
    EC_GROUP_get_curve_name,
    EC_GROUP_get_curve,
    EC_GROUP_clear_free,
    EC_GROUP_get_generator,
    EC_GROUP_get_order,
    EC_GROUP_get_degree,
    EC_GROUP_get_cofactor,
    EC_POINT_new,
    EC_POINT_clear_free,
    EC_POINT_get_affine_coordinates,
    EC_POINT_set_affine_coordinates,
    EC_KEY_generate_key,
    EC_KEY_get1_group,
    EC_KEY_get_private_key,
    EC_KEY_get_public_key,
    EC_KEY_marshal_curve_name,
    EC_KEY_parse_curve_name,
    ECDH_compute_key,
    ECDSA_size,
    ECDSA_sign,
    ECDSA_verify,
    X25519,
    X25519_keypair,
    ED25519_keypair,
    EVP_DigestSignInit,
    EVP_DigestVerifyInit,
    EVP_DigestSignUpdate,
    EVP_DigestVerifyUpdate,
    EVP_DigestSignFinal,
    EVP_DigestVerifyFinal,
    EVP_DigestSign,
    EVP_DigestVerify,
    EVP_PKEY_encrypt_init,
    EVP_PKEY_decrypt_init,
    EVP_PKEY_encrypt,
    EVP_PKEY_decrypt,
    EVP_PKEY_CTX_set_rsa_padding,
    EVP_PKEY_CTX_set_rsa_pss_saltlen,
    EVP_PKEY_CTX_set_rsa_mgf1_md,
    EVP_PKEY_CTX_set_rsa_oaep_md,
    EVP_PKEY_CTX_set_rsa_oaep_label,
}

/// A number below 0 comes with its size.
pub(super) struct Given(bool, pub(super) Limbs);

/// As `BigInteger.toByteArray` has it.
pub(super) fn given(bytes: &[u8]) -> Given {
    if bytes.first().is_some_and(|b| b & 0x80 != 0) {
        let other: Vec<u8> = bytes.iter().map(|b| !b).collect();
        return Given(true, sum(&from_bytes(&other), &[1]));
    }
    Given(false, from_bytes(bytes))
}

/// The same back: always with a byte in front for the sign.
pub(super) fn told(n: &[u32]) -> Vec<u8> {
    to_bytes(n, bits(n).div_ceil(8) + 1).expect("room")
}

/// A number of the digest's or 0.
fn kind(n: i64) -> Option<Kind> {
    KINDS.get((n as usize).wrapping_sub(1)).map(|k| k.1)
}

/// From eight numbers, of which those that aren't there are null.
fn new_rsa(all: [Option<Given>; 8]) -> Result<rsa::Key, rsa::Wrong> {
    let is_below = [0, 1, 2, 3, 4, 5, 6, 7].map(|i: usize| all[i].as_ref().is_some_and(|n| n.0));
    let [n, e, d, p, q, dp, dq, back] = all.map(|n| n.map(|n| n.1));
    let mut key = rsa::Key { n: n.unwrap_or_default(), ..rsa::Key::default() };
    // Each is looked at once those before are right.
    for (i, says) in [(0, "BAD_RSA_PARAMETERS"), (1, "BAD_E_VALUE"), (2, "D_OUT_OF_RANGE")] {
        if is_below[i] {
            key.checks()?;
            return Err(says);
        }
        match i {
            0 => key.e.clone_from(&e),
            1 => key.d.clone_from(&d),
            _ => {}
        }
    }
    if let (Some(_), Some(_), Some(p), Some(q), Some(dp), Some(dq), Some(back)) = (e, d, p, q, dp, dq, back) {
        key.checks()?;
        if is_below[3] || is_below[4] {
            return Err("N_NOT_EQUAL_P_Q");
        }
        key.primes = Some([p, q]);
        if is_below[5] || is_below[6] || is_below[7] {
            key.checks()?;
            return Err("CRT_VALUES_INCORRECT");
        }
        key.parts = Some([dp, dq, back]);
    }
    key.checks().map(|()| key)
}

fn new_curve(all: [Given; 6], cofactor: i64) -> Result<Curve, Trouble> {
    let [p, a, b, x, y, order] = all;
    let bad = |name| wrong("EC", name, ELSE);
    if p.0 || order.0 {
        return Err(crate::guest::Stop("a curve over a number below 0 on Android isn't modelled".into()).into());
    }
    let (p, order) = (p.1, order.1);
    if p.is_empty() {
        return Err(wrong("BN", "DIV_BY_ZERO", ELSE));
    }
    if bits(&p) > 66 * 8 || bits(&p) <= 2 || p[0] & 1 == 0 {
        return Err(bad("INVALID_FIELD"));
    }
    let within = |n: Given| {
        let left = rest(&n.1, &p);
        if n.0 {
            determino_base::crypto::big::less(&[], &left, &p)
        } else {
            left
        }
    };
    let (a, b) = (within(a), within(b));
    let mut curve = Curve { number: 0, p, a, b, g: Default::default(), order, cofactor: 1 };
    curve.g = point_of(&curve, &x, &y)?;
    if bits(&curve.order) > 66 * 8 {
        return Err(bad("INVALID_GROUP_ORDER"));
    }
    if cofactor != 1 {
        return Err(bad("INVALID_COFACTOR"));
    }
    if compared(&sum(&curve.order, &curve.order), &curve.p) != std::cmp::Ordering::Greater {
        return Err(bad("INVALID_GROUP_ORDER"));
    }
    if curve.order[0] & 1 == 0 {
        return Err(wrong("BN", "CALLED_WITH_EVEN_MODULUS", ELSE));
    }
    Ok(curve)
}

impl Objects {
    /// An object of the library's, which was there.
    pub(super) fn there(&self, n: i64) -> Result<&Thing, Trouble> {
        match n {
            -1 => Err(null(Some("contextObject == null"))),
            0 => Err(null(Some("ref == null"))),
            _ => self.things.get(&n).ok_or_else(|| gone("an object")),
        }
    }

    pub(super) fn key(&self, n: i64) -> Result<Key, Trouble> {
        match self.there(n)? {
            Thing::Key(k) => Ok(k.clone()),
            _ => Err(gone("a key")),
        }
    }

    fn curve(&self, n: i64) -> Result<Curve, Trouble> {
        match self.there(n)? {
            Thing::Curve(c) => Ok(c.clone()),
            _ => Err(gone("a curve")),
        }
    }

    fn point(&self, n: i64) -> Result<(Curve, Point), Trouble> {
        match self.there(n)? {
            Thing::Point(c, p) => Ok((c.clone(), p.clone())),
            _ => Err(gone("a point")),
        }
    }

    fn context(&mut self, n: i64) -> Result<&mut Context, Trouble> {
        match self.things.get_mut(&n) {
            Some(Thing::Context(c)) => Ok(c),
            _ => Err(gone("a use of a key")),
        }
    }

    /// An array that has to be there.
    pub(super) fn needed(&mut self, n: i64) -> Result<Vec<u8>, Trouble> {
        self.bytes(n).ok_or_else(|| null(None))
    }

    fn number(&mut self, n: i64) -> Result<Given, Trouble> {
        self.needed(n).map(|b| given(&b))
    }

    pub(super) fn adds_key(&mut self, key: Key) -> Result<Option<i64>, Trouble> {
        Ok(Some(self.adds(Thing::Key(key))))
    }

    pub(super) fn adds_bytes(&mut self, bytes: Vec<u8>) -> Result<Option<i64>, Trouble> {
        Ok(Some(self.adds(Thing::Bytes(bytes))))
    }

    /// Of the same size each time: an array of arrays.
    pub(super) fn adds_parts(&mut self, parts: Vec<Option<Vec<u8>>>) -> Result<Option<i64>, Trouble> {
        Ok(Some(self.adds(Thing::Parts(parts))))
    }

    /// What signs or verifies goes with the sum that it is of.
    fn begins_with(&mut self, a: &[i64], way: Way) -> Result<Option<i64>, Trouble> {
        self.sum(a[0])?;
        let (key, kind) = (self.key(a[2])?, kind(a[1]));
        if kind.is_none() && !key.is_whole() {
            return Err(null(Some("md == null")));
        }
        let old = self.sums[&a[0]].with;
        let mut context = match old {
            Some(n) => self.context(n)?.clone(),
            None => Context::new(&key, way),
        };
        context.way = way;
        let fits = match context.key {
            Key::X25519(..) => Err("OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE"),
            Key::Dsa(_) => Err("UNSUPPORTED_ALGORITHM"),
            Key::Ed25519(..) | Key::MlDsa(..) if kind.is_some() => Err("COMMAND_NOT_SUPPORTED"),
            Key::Ec(_) | Key::JavasEc(..) if kind == Some(Kind::Md5) => Err("INVALID_DIGEST_TYPE"),
            _ => Ok(()),
        };
        fits.map_err(|e| wrong("EVP", e, ELSE))?;
        context.kind = kind;
        let n = self.adds(Thing::Context(context));
        old.map(|n| self.things.remove(&n));
        self.sums.insert(a[0], Sums { inner: kind.map(Sum::new), with: Some(n), ..Sums::default() });
        Ok(Some(n))
    }

    fn sum(&self, n: i64) -> Result<&Sums, Trouble> {
        match n {
            -1 => Err(null(Some("contextObject == null"))),
            0 => Err(null(Some("ref == null"))),
            _ => self.sums.get(&n).ok_or_else(|| gone("a digest")),
        }
    }

    /// Which of them goes with this sum, and whether the sum is made of a text first.
    fn with(&self, n: i64) -> Result<(Context, Option<Sum>), Trouble> {
        let sums = self.sum(n)?;
        match sums.with.and_then(|c| self.things.get(&c)) {
            Some(Thing::Context(c)) => Ok((c.clone(), sums.inner.clone())),
            _ => Err(crate::guest::Stop("a signature that wasn't begun on Android isn't modelled".into()).into()),
        }
    }

    fn adds_text(&mut self, n: i64, text: &[u8]) -> Result<(), Trouble> {
        self.with(n)?;
        let sum = self.sums.get_mut(&n).and_then(|s| s.inner.as_mut());
        sum.ok_or_else(|| wrong("EVP", "OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE", ELSE))?.adds(text);
        Ok(())
    }
}

/// The raw ways of `javax.crypto.Cipher` and of signatures without a digest.
fn goes_raw(all: &mut Objects, a: &[i64], is_secret: bool, back: bool, random: &mut Stream) -> Result<Thing, Trouble> {
    let key = all.key(a[3])?;
    let (key, javas) = match key {
        Key::Rsa(k) => (k, None),
        Key::JavasRsa(k, at) => (k, Some(at)),
        // Nothing is thrown then.
        _ => return Ok(Thing::Bytes(vec![])),
    };
    let (from, to) = (all.needed(a[1])?, all.needed(a[2])?);
    let from = from.get(..a[0] as usize).ok_or_else(|| {
        Trouble::from(crate::guest::Stop("a read behind an array by BoringSSL on Android isn't modelled".into()))
    })?;
    if let (Some(at), true) = (javas, is_secret) {
        if !back && !matches!(a[4], PKCS1 | NO_PADDING) {
            return Err(wrong("RSA", "UNKNOWN_PADDING_TYPE", PADDING));
        }
        if to.len() < key.size() {
            return Err(behind());
        }
        let what = if back { Asked::Deciphers } else { Asked::SignsRsa };
        return Ok(Thing::ForJava(ForJava::to_rsa(what, (&key, at), a[4], from.to_vec(), PADDING)));
    }
    let padding = match a[4] {
        PKCS1 => Padding::Pkcs1,
        NO_PADDING => Padding::None,
        OAEP if is_secret == back => {
            let kinds = [Kind::Sha1; 2];
            let made =
                if back { key.deciphers_oaep(from, kinds, &[]) } else { key.enciphers_oaep(from, kinds, &[], random) };
            return made.map(Thing::Bytes).map_err(|e| wrong("RSA", e, PADDING));
        }
        _ => Padding::Unknown,
    };
    let made = match (is_secret, back) {
        (true, false) => key.signs_raw(from, padding),
        (false, true) => key.verifies_raw(from, padding),
        (false, false) => key.enciphers(from, padding, random),
        (true, true) => key.deciphers(from, padding),
    };
    let made = made.map_err(|e| wrong("RSA", e, PADDING))?;
    if made.len() > to.len() {
        Err(behind())
    } else {
        Ok(Thing::Bytes(made))
    }
}

fn behind() -> Trouble {
    crate::guest::Stop("a write behind an array by BoringSSL on Android isn't modelled".into()).into()
}

fn no_point() -> Trouble {
    let what = "the point of a key of Java's on Android, which ends the process";
    crate::guest::Stop(format!("{what}, isn't modelled")).into()
}

impl Keys {
    pub(super) fn named(name: &str) -> Option<Keys> {
        use serde::de::value::{Error, StrDeserializer};
        Keys::deserialize(StrDeserializer::<Error>::new(name)).ok()
    }

    /// Whether it wants something by chance: then 48 such bytes come as the last argument.
    pub(super) fn draws(self) -> bool {
        use Keys::*;
        matches!(
            self,
            RSA_generate_key_ex
                | RSA_public_encrypt
                | EC_KEY_generate_key
                | ECDSA_sign
                | X25519_keypair
                | ED25519_keypair
                | EVP_DigestSignFinal
                | EVP_DigestSign
                | EVP_PKEY_encrypt
        )
    }

    /// Whether a key of Java's may have to be asked for it.
    pub(super) fn asks(self) -> bool {
        use Keys::*;
        let raw = matches!(self, RSA_private_encrypt | RSA_private_decrypt | ECDSA_sign | EVP_PKEY_decrypt);
        raw || matches!(self, EVP_DigestSignFinal | EVP_DigestSign)
    }

    /// Which argument what it makes goes into, and from where there.
    pub(super) fn fills(self) -> Option<(u16, Option<u16>)> {
        use Keys::*;
        match self {
            RSA_private_encrypt | RSA_public_decrypt | RSA_public_encrypt | RSA_private_decrypt | ECDSA_sign => {
                Some((2, None))
            }
            ECDH_compute_key => Some((0, Some(1))),
            X25519 => Some((0, None)),
            EVP_PKEY_encrypt | EVP_PKEY_decrypt => Some((1, Some(2))),
            _ => None,
        }
    }

    /// How many arrays it gives back in one, or fills.
    pub(super) fn parts(self) -> usize {
        use Keys::*;
        match self {
            get_RSA_private_params => 8,
            EC_GROUP_get_curve => 3,
            _ => 2,
        }
    }

    pub(super) fn goes(self, all: &mut Objects, a: &[i64]) -> Result<Option<i64>, Trouble> {
        use Keys::*;
        let mut random = Stream::new(&[]);
        let a = match a.split_last() {
            Some((seed, a)) if self.draws() => {
                random = Stream::new(&all.needed(*seed)?);
                a
            }
            _ => a,
        };
        match self {
            wrap_RSA_private_key_pkcs8 | wrap_RSA_public_key_x509 => {
                let bytes = all.bytes(a[0]).ok_or_else(|| null(Some("rawKeyBytes == null")))?;
                let is_secret = self == wrap_RSA_private_key_pkcs8;
                let what = if is_secret { "private" } else { "public" };
                let key = rsa::Key::read(&bytes, is_secret);
                let key = Key::Rsa(key.ok_or_else(|| says(PARSING, &format!("Error parsing RSA {what} key")))?);
                all.adds_bytes(if is_secret { key.written_secret()? } else { key.written_public()? })
            }
            wrap_EC_private_key_pkcs8 => {
                let bytes = all.bytes(a[0]).ok_or_else(|| null(Some("rawKeyBytes == null")))?;
                let mut r = Reader(&bytes);
                let key = EcKey::read(&mut r, None).map_err(|e| wrong(e.0, e.1, PARSING))?;
                if !r.is_done() {
                    return Err(says(PARSING, "Unknown BoringSSL error"));
                }
                all.adds_bytes(Key::Ec(key).written_secret()?)
            }
            wrap_EC_public_key_x509 => {
                let bytes = all.bytes(a[0]).ok_or_else(|| null(Some("rawKeyBytes == null")))?;
                let name = all.bytes(a[1]).ok_or_else(|| null(Some("curveName == null")))?;
                let Some(curve) = Curve::named(&String::from_utf8_lossy(&name)) else {
                    return Err(says(PARSING, "Error parsing EC public key: unknown curve name"));
                };
                let point = curve.read(&bytes).ok_or_else(|| says(PARSING, "Error parsing EC public key"))?;
                all.adds_bytes(Key::Ec(EcKey { curve, point, secret: None, alone: false }).written_public()?)
            }
            unwrap_RSA_private_key_pkcs8
            | unwrap_RSA_public_key_x509
            | unwrap_EC_private_key_pkcs8
            | unwrap_EC_public_key_x509 => {
                let bytes = all.bytes(a[0]).ok_or_else(|| null(Some("rawKeyBytes == null")))?;
                let is_secret = matches!(self, unwrap_RSA_private_key_pkcs8 | unwrap_EC_private_key_pkcs8);
                let is_rsa = matches!(self, unwrap_RSA_private_key_pkcs8 | unwrap_RSA_public_key_x509);
                let mut r = Reader(&bytes);
                let (key, what) = match is_secret {
                    true => (Key::read_secret(&mut r, &|_| true), "PKCS#8 private"),
                    false => (Key::read_public(&mut r, &|_| true), "X.509 SPKI public"),
                };
                let key = key.and_then(|k| if r.is_done() { Ok(k) } else { Err(BAD_KEY) });
                let made = match or_says(key, &format!("Error parsing {what} key"))? {
                    Key::Rsa(k) if is_rsa => k.written(is_secret).expect("all there"),
                    Key::Ec(k) if !is_rsa && is_secret => k.written(true, false).expect("all there"),
                    Key::Ec(k) if !is_rsa => k.curve.written(&k.point),
                    _ if is_rsa => return Err(says(PARSING, "Key is not an RSA key")),
                    _ => return Err(says(PARSING, "Key is not an EC key")),
                };
                all.adds_bytes(made)
            }
            EVP_PKEY_new_RSA => {
                let mut i = 0;
                let numbers = [(); 8].map(|()| {
                    i += 1;
                    all.bytes(a[i - 1]).map(|b| given(&b))
                });
                if numbers[1].is_none() && numbers[2].is_none() {
                    return Err(says(ARGUMENT, "e == null && d == null"));
                }
                if numbers[0].is_none() {
                    return Err(null(None));
                }
                let key = new_rsa(numbers).map_err(|e| wrong("RSA", e, ELSE))?;
                all.adds_key(Key::Rsa(key))
            }
            getRSAPrivateKeyWrapper => {
                let n = all.number(a[1])?;
                if n.0 {
                    let what = "a modulus below 0 for a key of Java's on Android isn't modelled";
                    return Err(crate::guest::Stop(what.into()).into());
                }
                all.adds_key(Key::JavasRsa(rsa::Key { n: n.1, ..rsa::Key::default() }, a[0]))
            }
            getECPrivateKeyWrapper => {
                let curve = all.curve(a[1])?;
                all.adds_key(Key::JavasEc(curve, a[0]))
            }
            EVP_PKEY_new_EC_KEY => {
                let curve = all.curve(a[0])?;
                let point = if a[1] == -1 { None } else { Some(all.point(a[1])?) };
                let secret = all.bytes(a[2]).map(|b| given(&b));
                let point = match point {
                    None => None,
                    Some((_, None)) => return Err(wrong("EC", "POINT_AT_INFINITY", ELSE)),
                    Some((of, _)) if of != curve => return Err(wrong("EC", "GROUP_MISMATCH", ELSE)),
                    Some((_, p)) => p,
                };
                let secret = secret.map(|s| secret_of(&curve, &s, ELSE)).transpose()?;
                let made = secret.as_ref().and_then(|s| curve.generated(s));
                if let (Some(a), Some(b)) = (&point, &made) {
                    if a != b {
                        return Err(wrong("EC", "INVALID_PRIVATE_KEY", ELSE));
                    }
                }
                let point = point.or(made).ok_or_else(|| wrong("EC", "passed a null parameter", ELSE))?;
                all.adds_key(Key::Ec(EcKey { curve, point, secret, alone: false }))
            }
            EVP_PKEY_type => Ok(Some(all.key(a[0]).map(|k| k.number())?)),
            EVP_PKEY_print_public | EVP_PKEY_print_params => {
                let text = all.key(a[0])?.printed(self == EVP_PKEY_print_params, 0).concat();
                all.adds_bytes(text.into_bytes())
            }
            EVP_PKEY_cmp => Ok(Some(all.key(a[0])?.is_same(&all.key(a[1])?))),
            EVP_marshal_private_key => {
                let made = all.key(a[0])?.written_secret()?;
                all.adds_bytes(made)
            }
            EVP_marshal_public_key => {
                let made = all.key(a[0])?.written_public()?;
                all.adds_bytes(made)
            }
            EVP_parse_private_key | EVP_raw_X25519_private_key => {
                let bytes = all.needed(a[0])?;
                let key = Key::read_secret(&mut Reader(&bytes), &|_| true);
                let key = or_says(key, "Error parsing private key")?;
                match key {
                    _ if self == EVP_parse_private_key => all.adds_key(key),
                    Key::X25519(Some(k), _) => all.adds_bytes(k.to_vec()),
                    _ => Err(says(KEY, "Invalid key type")),
                }
            }
            EVP_parse_public_key => {
                let bytes = all.needed(a[0])?;
                let key = Key::read_public(&mut Reader(&bytes), &|_| true);
                all.adds_key(or_says(key, "Error parsing public key")?)
            }
            EVP_PKEY_from_private_key_info | EVP_PKEY_from_subject_public_key_info => {
                let bytes = all.bytes(a[0]).ok_or_else(|| null(Some("key_java_bytes == null")))?;
                let which = all.needed(a[1])?;
                let which = which.chunks_exact(4).map(|n| i32::from_le_bytes(n.try_into().expect("four")) as i64);
                let which: Vec<_> = which.collect();
                if which.is_empty() {
                    return Err(says(ARGUMENT, "algs.length == 0"));
                }
                if which.iter().any(|n| !matches!(*n, X25519_ID | ED25519_ID) && ml_dsa(*n).is_none()) {
                    return Err(says(ARGUMENT, "unsupported pkeyType"));
                }
                let of = |n| which.contains(&n);
                // Nothing may stand behind these.
                let mut r = Reader(&bytes);
                let (key, what) = match self {
                    EVP_PKEY_from_private_key_info => (Key::read_secret(&mut r, &of), "private"),
                    _ => (Key::read_public(&mut r, &of), "public"),
                };
                let key = key.and_then(|k| if r.is_done() { Ok(k) } else { Err(BAD_KEY) });
                all.adds_key(or_says(key, &format!("Error parsing {what} key"))?)
            }
            EVP_PKEY_from_raw_private_key | EVP_PKEY_from_raw_public_key => {
                let bytes = all.bytes(a[1]).ok_or_else(|| null(Some("key_java_bytes == null")))?;
                let is_secret = self == EVP_PKEY_from_raw_private_key;
                let (k, what) = (bytes32(&bytes), if is_secret { "private" } else { "public" });
                let key = match a[0] {
                    X25519_ID if is_secret => k.map(Key::secret_x25519),
                    ED25519_ID if is_secret => k.map(Key::secret_ed25519),
                    X25519_ID => k.map(|k| Key::X25519(None, k)),
                    ED25519_ID => k.map(|k| Key::Ed25519(None, k)),
                    _ if is_secret => return Err(says(ARGUMENT, "unsupported pkey_type")),
                    n => match ml_dsa(n) {
                        Some(set) => Key::told_ml_dsa(set, &bytes),
                        None => return Err(says(ARGUMENT, "unsupported pkeyType")),
                    },
                };
                all.adds_key(key.ok_or_else(|| says(PARSING, &format!("Error parsing {what} key")))?)
            }
            EVP_PKEY_get_raw_private_key | EVP_PKEY_get_raw_public_key => {
                let other = || wrong("EVP", "OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE", ELSE);
                let (secret, public) = match all.key(a[0])? {
                    Key::X25519(secret, public) | Key::Ed25519(secret, public) => (secret, public),
                    Key::MlDsa(_, _, public) if self == EVP_PKEY_get_raw_public_key => return all.adds_bytes(public),
                    _ => return Err(other()),
                };
                let found = match self {
                    EVP_PKEY_get_raw_public_key => public,
                    _ => secret.ok_or_else(|| wrong("EVP", "NOT_A_PRIVATE_KEY", ELSE))?,
                };
                all.adds_bytes(found.to_vec())
            }
            EVP_PKEY_from_private_seed => {
                let bytes = all.bytes(a[1]).ok_or_else(|| null(Some("javaSeedBytes == null")))?;
                let set = ml_dsa(a[0]).ok_or_else(|| says(KEY, "unsupported pkeyType"))?;
                let key = Key::secret_ml_dsa(set, &bytes);
                all.adds_key(key.ok_or_else(|| says(PARSING, "Error parsing private key"))?)
            }
            EVP_PKEY_get_private_seed => match all.key(a[0])? {
                Key::MlDsa(_, Some(seed), _) => all.adds_bytes(seed.to_vec()),
                Key::MlDsa(..) => Err(wrong("EVP", "NOT_A_PRIVATE_KEY", ELSE)),
                _ => Err(wrong("EVP", "OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE", ELSE)),
            },
            RSA_generate_key_ex => {
                let Given(is_below, e) = all.number(a[1])?;
                if is_below {
                    return Err(wrong("RSA", "BAD_E_VALUE", ELSE));
                }
                let key = rsa::Key::new(a[0].max(0) as usize, &e, &mut random);
                all.adds_key(Key::Rsa(key.map_err(|e| wrong("RSA", e, ELSE))?))
            }
            RSA_size => match all.key(a[0])? {
                Key::Rsa(k) | Key::JavasRsa(k, _) => Ok(Some(k.size() as i64)),
                _ => Err(says(ELSE, "RSA_size failed")),
            },
            RSA_private_encrypt | RSA_public_decrypt | RSA_public_encrypt | RSA_private_decrypt => {
                let is_secret = matches!(self, RSA_private_encrypt | RSA_private_decrypt);
                let back = matches!(self, RSA_public_decrypt | RSA_private_decrypt);
                let made = goes_raw(all, a, is_secret, back, &mut random)?;
                Ok(Some(all.adds(made)))
            }
            get_RSA_public_params => {
                let key = all.key(a[0])?;
                let key = key.rsa(ELSE)?;
                let e = key.e.as_ref().ok_or_else(|| null(Some("e")))?;
                all.adds_parts(vec![Some(told(&key.n)), Some(told(e))])
            }
            get_RSA_private_params => {
                let key = all.key(a[0])?;
                let key = key.rsa(ELSE)?;
                let mut parts = vec![Some(&key.n), key.e.as_ref(), key.d.as_ref()];
                parts.extend((0..2).map(|i| key.primes.as_ref().map(|p| &p[i])));
                parts.extend((0..3).map(|i| key.parts.as_ref().map(|p| &p[i])));
                all.adds_parts(parts.into_iter().map(|n| n.map(|n| told(n))).collect())
            }
            EC_GROUP_new_by_curve_name => {
                let name = all.needed(a[0])?;
                let curve = Curve::named(&String::from_utf8_lossy(&name));
                Ok(Some(curve.map_or(0, |c| all.adds(Thing::Curve(c)))))
            }
            EC_GROUP_new_arbitrary => {
                if a[6] < 1 {
                    return Err(says(ARGUMENT, "cofactor < 1"));
                }
                let mut numbers = vec![];
                for n in &a[..6] {
                    numbers.push(all.number(*n)?);
                }
                let curve = new_curve(numbers.try_into().ok().expect("six"), a[6])?;
                Ok(Some(all.adds(Thing::Curve(curve))))
            }
            EC_GROUP_get_curve_name => {
                let curve = all.curve(a[0])?;
                if curve.number == 0 {
                    return Ok(Some(0));
                }
                all.adds_bytes(curves::NAMED[curve.number - 1].0.into())
            }
            EC_GROUP_get_curve => {
                let c = all.curve(a[0])?;
                all.adds_parts([c.p, c.a, c.b].iter().map(|n| Some(told(n))).collect())
            }
            EC_GROUP_clear_free | EC_POINT_clear_free => {
                if a[0] == 0 {
                    return Err(null(Some("group == null")));
                }
                all.things.remove(&a[0]);
                Ok(None)
            }
            EC_GROUP_get_generator => {
                let curve = all.curve(a[0])?;
                let point = Some(curve.g.clone());
                Ok(Some(all.adds(Thing::Point(curve, point))))
            }
            EC_GROUP_get_order => {
                let order = told(&all.curve(a[0])?.order);
                all.adds_bytes(order)
            }
            EC_GROUP_get_degree => Ok(Some(bits(&all.curve(a[0])?.p) as i64)),
            EC_GROUP_get_cofactor => {
                let n = told(&[all.curve(a[0])?.cofactor]);
                all.adds_bytes(n)
            }
            EC_POINT_new => {
                let curve = all.curve(a[0])?;
                Ok(Some(all.adds(Thing::Point(curve, None))))
            }
            EC_POINT_get_affine_coordinates => {
                let (curve, (of, point)) = (all.curve(a[0])?, all.point(a[1])?);
                if of != curve {
                    return Err(wrong("EC", "INCOMPATIBLE_OBJECTS", ELSE));
                }
                let (x, y) = point.ok_or_else(|| wrong("EC", "POINT_AT_INFINITY", ELSE))?;
                all.adds_parts(vec![Some(told(&x)), Some(told(&y))])
            }
            EC_POINT_set_affine_coordinates => {
                let (curve, (of, _)) = (all.curve(a[0])?, all.point(a[1])?);
                let (x, y) = (all.number(a[2])?, all.number(a[3])?);
                if of != curve {
                    return Err(wrong("EC", "INCOMPATIBLE_OBJECTS", ELSE));
                }
                let point = point_of(&curve, &x, &y);
                // One that isn't right leaves the base there, so that nobody goes on with it.
                let now = point.as_ref().map_or_else(|_| curve.g.clone(), |p| p.clone());
                all.things.insert(a[1], Thing::Point(curve, Some(now)));
                point.map(|_| None)
            }
            EC_KEY_generate_key => {
                let curve = all.curve(a[0])?;
                if bits(&curve.order) < 224 {
                    return Err(wrong("EC", "INVALID_GROUP_ORDER", ELSE));
                }
                let secret = curve.drawn(&mut random);
                all.adds_key(Key::Ec(EcKey::of(curve, secret)))
            }
            EC_KEY_get1_group => match all.key(a[0])? {
                Key::Ec(EcKey { curve, .. }) | Key::JavasEc(curve, _) => Ok(Some(all.adds(Thing::Curve(curve)))),
                _ => Err(says(ELSE, "not EC key")),
            },
            EC_KEY_get_private_key => {
                let key = all.key(a[0])?;
                if let Key::JavasEc(..) = key {
                    return Err(null(Some("privkey")));
                }
                let secret = key.ec(ELSE)?.secret.as_ref().ok_or_else(|| null(Some("privkey")))?;
                all.adds_bytes(told(secret))
            }
            EC_KEY_get_public_key => {
                let key = all.key(a[0])?;
                if let Key::JavasEc(..) = key {
                    return Err(says(ELSE, "EC_POINT_dup"));
                }
                let key = key.ec(ELSE)?;
                Ok(Some(all.adds(Thing::Point(key.curve.clone(), Some(key.point.clone())))))
            }
            EC_KEY_marshal_curve_name => {
                let io = |text| says("java/io/IOException", text);
                let curve = all.curve(a[0]).map_err(|e| match e {
                    Trouble::Throw(..) => io("Invalid group pointer"),
                    e => e,
                })?;
                all.adds_bytes(curve.oid().ok_or_else(|| io("Error writing ASN.1 encoding"))?)
            }
            EC_KEY_parse_curve_name => {
                let io = |text| says("java/io/IOException", text);
                let bytes = all.bytes(a[0]).ok_or_else(|| io("Null EC curve name"))?;
                let mut r = Reader(&bytes);
                let curve = r.takes(NAME).filter(|_| r.is_done()).and_then(|n| Curve::by_oid(n.0));
                let curve = curve.ok_or_else(|| io("Error reading ASN.1 encoding"))?;
                Ok(Some(all.adds(Thing::Curve(curve))))
            }
            ECDH_compute_key => {
                let (public, secret) = (all.key(a[2])?, all.key(a[3])?);
                let out = all.needed(a[0])?;
                let room = out.len() as i64 - a[1];
                if a[1] < 0 || room < 0 {
                    return Err(Trouble::Throw("java/lang/ArrayIndexOutOfBoundsException", None));
                }
                if let Key::JavasEc(..) = public {
                    return Err(says(KEY, "Unknown BoringSSL error"));
                }
                let public = public.ec(KEY)?;
                if let Key::JavasEc(..) = secret {
                    return Err(wrong("ECDH", "NO_PRIVATE_VALUE", KEY));
                }
                let secret = secret.ec(KEY)?;
                let n = secret.secret.as_ref().ok_or_else(|| wrong("ECDH", "NO_PRIVATE_VALUE", KEY))?;
                if public.curve != secret.curve {
                    return Err(wrong("EC", "INCOMPATIBLE_OBJECTS", KEY));
                }
                let point = secret.curve.multiplied(n, &Some(public.point.clone()));
                let (x, _) = point.ok_or_else(|| wrong("ECDH", "POINT_ARITHMETIC_FAILURE", KEY))?;
                let mut made = to_bytes(&x, secret.curve.size()).expect("less than p");
                made.truncate(room as usize);
                all.adds_bytes(made)
            }
            ECDSA_size => match all.key(a[0])? {
                Key::Ec(EcKey { curve, .. }) | Key::JavasEc(curve, _) => Ok(Some(signature_size(&curve) as i64)),
                _ => Err(says(ELSE, "ECDSA_size failed")),
            },
            ECDSA_sign | ECDSA_verify => {
                let key = all.key(a[3])?;
                // Nothing is thrown for another.
                if !matches!(key, Key::Ec(_) | Key::JavasEc(..)) {
                    return if self == ECDSA_sign { all.adds_bytes(vec![]) } else { Ok(Some(-1)) };
                }
                let (data, signature) = (all.needed(a[0])?, all.bytes(a[2]));
                let data = part(&data, 0, a[1], "dataLen")?;
                let signature = signature.ok_or_else(|| null(None))?;
                let key = match key {
                    Key::JavasEc(curve, at) if self == ECDSA_sign => {
                        let asks = ForJava::to_ec((&curve, at), data);
                        return if signature.len() < asks.most {
                            Err(behind())
                        } else {
                            Ok(Some(all.adds(Thing::ForJava(asks))))
                        };
                    }
                    Key::JavasEc(..) => return Err(wrong("ECDSA", "MISSING_PARAMETERS", ELSE)),
                    Key::Ec(k) => k,
                    _ => unreachable!("one of these, as just seen"),
                };
                if self == ECDSA_verify {
                    return Ok(Some(key.verifies(data, &signature) as i64));
                }
                let made = key.signs(data, &mut random)?;
                if made.len() > signature.len() {
                    return Err(behind());
                }
                all.adds_bytes(made)
            }
            X25519 => {
                let mut keys = [[0; 32]; 3];
                for (i, what) in ["Output", "Private key", "Public key"].iter().enumerate() {
                    let bytes = all.needed(a[i])?;
                    let size = || says(ARGUMENT, &format!("{what} array length != 32"));
                    keys[i] = bytes32(&bytes).ok_or_else(size)?;
                }
                let made = curves::x25519(&keys[1], &keys[2]);
                all.adds_bytes(made.ok_or_else(|| says(KEY, "Unknown BoringSSL error"))?.to_vec())
            }
            X25519_keypair | ED25519_keypair => {
                let (public, secret) = (all.needed(a[0])?, all.needed(a[1])?);
                let wrong = match (self, public.len(), secret.len()) {
                    (X25519_keypair, 32, 32) | (ED25519_keypair, 32, 64) => None,
                    (X25519_keypair, ..) => Some("Output key array length != 32"),
                    (_, 32, _) => Some("Output private key array length != 64"),
                    _ => Some("Output public key array length != 32"),
                };
                if let Some(text) = wrong {
                    return Err(says(ARGUMENT, text));
                }
                let mut secret = bytes32(&random.takes(32)).expect("32");
                let (public, secret) = if self == X25519_keypair {
                    // So that no library takes it for one that it has to change.
                    secret[0] |= 7;
                    secret[31] = secret[31] & 63 | 128;
                    (curves::x25519_public(&secret), secret.to_vec())
                } else {
                    let public = curves::ed25519_public(&secret);
                    (public, [secret, public].concat())
                };
                all.adds_parts(vec![Some(public.to_vec()), Some(secret)])
            }
            EVP_DigestSignInit => all.begins_with(a, Way::Signs),
            EVP_DigestVerifyInit => all.begins_with(a, Way::Verifies),
            EVP_DigestSignUpdate | EVP_DigestVerifyUpdate => {
                all.sum(a[0])?;
                let bytes = all.bytes(a[1]).ok_or_else(|| null(Some("inBytes")))?;
                let text = part(&bytes, a[2], a[3], "inBytes")?;
                if !text.is_empty() {
                    all.adds_text(a[0], text)?;
                }
                Ok(None)
            }
            EVP_DigestSignFinal | EVP_DigestSign => {
                all.sum(a[0])?;
                let bytes = if self == EVP_DigestSign {
                    Some(all.bytes(a[1]).ok_or_else(|| null(Some("inBytes")))?)
                } else {
                    None
                };
                let text = bytes.as_ref().map(|b| part(b, a[2], a[3], "inBytes")).transpose()?;
                let made = match (all.with(a[0])?, text) {
                    ((Context { key: Key::Ed25519(seed, public), .. }, None), Some(text)) => {
                        let seed = seed.ok_or_else(|| wrong("EVP", "NOT_A_PRIVATE_KEY", ELSE))?;
                        curves::ed25519_signs(&seed, &public, text)
                    }
                    ((Context { key: Key::MlDsa(set, seed, _), label, .. }, None), Some(text)) => {
                        let seed = seed.ok_or_else(|| wrong("EVP", "NOT_A_PRIVATE_KEY", ELSE))?;
                        Set::by_number(set).signs(&seed, text, &label, &random.takes(32))
                    }
                    ((_, None), _) => return Err(wrong("EVP", "OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE", ELSE)),
                    ((context, Some(mut sum)), text) => {
                        sum.adds(text.unwrap_or_default());
                        all.adds_text(a[0], text.unwrap_or_default())?;
                        let digest = sum.ends();
                        if let Some(asks) = context.asks_to_sign(&digest, &mut random)? {
                            return Ok(Some(all.adds(Thing::ForJava(asks))));
                        }
                        context.signs(&digest, &mut random)?
                    }
                };
                all.adds_bytes(made)
            }
            EVP_DigestVerifyFinal | EVP_DigestVerify => {
                all.sum(a[0])?;
                let signature = all.needed(a[1])?;
                let signature = part(&signature, a[2], a[3], "signature")?;
                let bytes = if self == EVP_DigestVerify { Some(all.needed(a[4])?) } else { None };
                let text = bytes.as_ref().map(|b| part(b, a[5], a[6], "data")).transpose()?;
                let fits = match (all.with(a[0])?, text) {
                    ((Context { key, label, .. }, None), Some(text)) => key.verifies_whole(text, &label, signature),
                    ((_, None), _) => false,
                    ((context, Some(mut sum)), text) => {
                        sum.adds(text.unwrap_or_default());
                        all.adds_text(a[0], text.unwrap_or_default())?;
                        context.verifies(&sum.ends(), signature)
                    }
                };
                Ok(Some(fits as i64))
            }
            EVP_PKEY_encrypt_init | EVP_PKEY_decrypt_init => {
                let key = all.key(a[0])?;
                if let Key::Dsa(_) = key {
                    return Err(wrong("EVP", "UNSUPPORTED_ALGORITHM", KEY));
                }
                let (Key::Rsa(_) | Key::JavasRsa(..)) = key else {
                    return Err(wrong("EVP", "OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE", KEY));
                };
                let way = if self == EVP_PKEY_encrypt_init { Way::Enciphers } else { Way::Deciphers };
                Ok(Some(all.adds(Thing::Context(Context::new(&key, way)))))
            }
            EVP_PKEY_encrypt | EVP_PKEY_decrypt => {
                all.there(a[0])?;
                let (out, text) = (all.needed(a[1])?, all.needed(a[3])?);
                let room = room(out.len() as i64, a[2], "outBytes")?;
                let text = part(&text, a[4], a[5], "inBytes")?;
                let context = all.context(a[0])?.clone();
                if (context.way == Way::Enciphers) != (self == EVP_PKEY_encrypt) {
                    let what = "a key that enciphers with what was begun to decipher on Android isn't modelled";
                    return Err(crate::guest::Stop(what.into()).into());
                }
                if room < context.key.rsa(ELSE)?.size() {
                    return Err(wrong("EVP", "BUFFER_TOO_SMALL", PADDING));
                }
                if let (Way::Deciphers, Key::JavasRsa(k, at)) = (context.way, &context.key) {
                    let is_oaep = context.padding == OAEP;
                    let padding = if is_oaep { NO_PADDING } else { context.padding };
                    let mut asks = ForJava::to_rsa(Asked::Deciphers, (k, *at), padding, text.to_vec(), PADDING);
                    asks.of_oaep = is_oaep.then(|| (context.kinds_in_oaep(), context.label.clone()));
                    return Ok(Some(all.adds(Thing::ForJava(asks))));
                }
                let made = context.goes(text, &mut random)?;
                all.adds_bytes(made)
            }
            EVP_PKEY_CTX_set_rsa_padding | EVP_PKEY_CTX_set_rsa_pss_saltlen => {
                if a[0] == 0 {
                    return Err(null(Some("ctx == null")));
                }
                let context = all.context(a[0])?;
                let set = match self {
                    EVP_PKEY_CTX_set_rsa_padding => context.sets_padding(a[1]),
                    _ => context.sets_salt(a[1]),
                };
                set.map(|()| None).map_err(|e| wrong("EVP", e, PARAMETER))
            }
            EVP_PKEY_CTX_set_rsa_mgf1_md | EVP_PKEY_CTX_set_rsa_oaep_md => {
                if a[0] == 0 {
                    return Err(null(Some("pkeyCtx == null")));
                }
                let kind = kind(a[1]).ok_or_else(|| null(Some("md == null")))?;
                let context = all.context(a[0])?;
                let set = match self {
                    EVP_PKEY_CTX_set_rsa_mgf1_md => context.sets_mask(kind),
                    _ => context.for_oaep().map(|()| context.kind = Some(kind)),
                };
                set.map(|()| None).map_err(|e| wrong("EVP", e, PARAMETER))
            }
            EVP_PKEY_CTX_set1_signature_context_string => {
                if a[0] == 0 {
                    return Err(null(Some("pkeyCtx == null")));
                }
                let of = all.needed(a[1])?;
                let context = all.context(a[0])?;
                let why = match context.key {
                    _ if context.is_crypt() => "INVALID_OPERATION",
                    Key::MlDsa(..) if of.len() > 255 => "INVALID_PARAMETERS",
                    Key::MlDsa(..) => {
                        context.label = of;
                        return Ok(None);
                    }
                    _ => "COMMAND_NOT_SUPPORTED",
                };
                Err(wrong("EVP", why, ELSE))
            }
            EVP_PKEY_CTX_set_rsa_oaep_label => {
                if a[0] == 0 {
                    return Err(null(Some("pkeyCtx == null")));
                }
                let label = all.needed(a[1])?;
                let context = all.context(a[0])?;
                context.for_oaep().map_err(|e| wrong("EVP", e, PARAMETER))?;
                context.label = label;
                Ok(None)
            }
        }
    }
}

const X25519_ID: i64 = X25519;
const ED25519_ID: i64 = ED25519;
