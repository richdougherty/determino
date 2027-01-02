//! The keys of elliptic curves, and the curves and points that go with them.

use super::key::name_is;
use super::Given;
use crate::jvm::native::art::crypto::errors::{wrong, Why, ELSE, NO_CURVE};
use crate::jvm::Trouble;
use determino_base::crypto::big::{bits, compared, from_bytes, to_bytes, Limbs};
use determino_base::crypto::curves::{self, Curve};
use determino_base::crypto::der::{item, number, open, Reader, BITS, BYTES, NAME, NUMBER, SEQUENCE};
use determino_base::crypto::digests::Stream;
use serde::{Deserialize, Serialize};
use std::cmp::Ordering::Less;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct EcKey {
    pub(super) curve: Curve,
    pub(super) point: (Limbs, Limbs),
    pub(super) secret: Option<Limbs>,
    /// Whether it came without its point, and is written without.
    pub(super) alone: bool,
}

impl EcKey {
    /// Its curve, and the part that is kept.
    pub(crate) fn parts(self) -> (Curve, Option<Limbs>) {
        (self.curve, self.secret)
    }

    pub(crate) fn of(curve: Curve, secret: Limbs) -> EcKey {
        let point = curve.generated(&secret).expect("from 1 to below the order");
        EcKey { curve, point, secret: Some(secret), alone: false }
    }

    /// As RFC 5915 has it. `curve`: the one that stood before it.
    pub(crate) fn read(all: &mut Reader, curve: Option<Curve>) -> Result<EcKey, Why> {
        let bad = ("EC", "DECODE_ERROR");
        let mut r = all.takes(SEQUENCE).ok_or(bad)?;
        if r.small() != Some(1) {
            return Err(bad);
        }
        let secret = r.takes(BYTES).ok_or(bad)?;
        let mut curve = curve;
        if r.is_next(open(0, true)) {
            let mut held = r.takes(open(0, true)).ok_or(bad)?;
            let is_other = |c: &Curve| curve.as_ref().is_some_and(|own| own != c);
            let named = match curve_read(&mut held) {
                Ok(c) if is_other(&c) => return Err(("EC", "GROUP_MISMATCH")),
                Err(NO_CURVE) if curve.is_some() => return Err(("EC", "GROUP_MISMATCH")),
                made => made?,
            };
            if !held.is_done() {
                return Err(bad);
            }
            curve = Some(named);
        }
        let curve = curve.ok_or(("EC", "MISSING_PARAMETERS"))?;
        let secret = from_bytes(secret.0);
        match compared(&secret, &curve.order) {
            Less if secret.is_empty() => return Err(("EC", "INVALID_PRIVATE_KEY")),
            Less => {}
            // More words of 64 bits than the order has.
            _ if bits(&secret).div_ceil(64) > bits(&curve.order).div_ceil(64) => return Err(("BN", "BIGNUM_TOO_LONG")),
            _ => return Err(("EC", "INVALID_SCALAR")),
        }
        let mut key = EcKey::of(curve, secret);
        key.alone = true;
        let mut told = None;
        if r.is_next(open(1, true)) {
            let mut held = r.takes(open(1, true)).ok_or(bad)?;
            let bits = held.whole_bits().filter(|p| !p.is_done()).ok_or(bad)?;
            told = Some(point_read(&key.curve, bits.0)?);
            if !held.is_done() {
                return Err(bad);
            }
            key.alone = false;
        }
        if !r.is_done() {
            return Err(bad);
        }
        match told {
            Some(p) if p != key.point => Err(("EC", "INVALID_PRIVATE_KEY")),
            _ => Ok(key),
        }
    }

    pub(crate) fn written(&self, with_curve: bool, with_point: bool) -> Option<Vec<u8>> {
        let secret = to_bytes(self.secret.as_ref()?, bits(&self.curve.order).div_ceil(8))?;
        let mut all = [number(&[1]), item(BYTES, &[&secret])].concat();
        if with_curve {
            all.extend(item(open(0, true), &[&self.curve.oid()?]));
        }
        if with_point {
            all.extend(item(open(1, true), &[&item(BITS, &[&[0], &self.curve.written(&self.point)])]));
        }
        Some(item(SEQUENCE, &[&all]))
    }

    pub(crate) fn signs(&self, digest: &[u8], random: &mut Stream) -> Result<Vec<u8>, Trouble> {
        let secret = self.secret.as_ref().ok_or_else(|| wrong("ECDSA", "passed a null parameter", ELSE))?;
        if bits(&self.curve.order) < 224 {
            return Err(wrong("EC", "INVALID_GROUP_ORDER", ELSE));
        }
        loop {
            let once = self.curve.drawn(random);
            if let Some(made) = self.curve.signs(secret, digest, &once) {
                return Ok(curves::signature(&made));
            }
        }
    }

    pub(crate) fn verifies(&self, digest: &[u8], signature: &[u8]) -> bool {
        self.verified(digest, signature).is_ok()
    }

    pub(crate) fn verified(&self, digest: &[u8], signature: &[u8]) -> Result<(), Why> {
        let bad = ("ECDSA", "BAD_SIGNATURE");
        let mut all = Reader(signature);
        let mut both = all.takes(SEQUENCE).ok_or(bad)?;
        let mut next = || both.number_or_why().map_err(|e| ("BN", e));
        let made = (next()?, next()?);
        let is_it = both.is_done() && all.is_done() && self.curve.verifies(&self.point, digest, &made);
        if is_it {
            Ok(())
        } else {
            Err(bad)
        }
    }
}

/// The most that a signature with this curve takes.
pub(crate) fn signature_size(curve: &Curve) -> usize {
    let n = number(&from_bytes(&vec![0xff; bits(&curve.order).div_ceil(8)]));
    item(SEQUENCE, &[&n, &n]).len()
}

/// A curve by its name, or by all of its numbers (RFC 3279): then only one that has a name too.
pub(crate) fn curve_read(r: &mut Reader) -> Result<Curve, Why> {
    let bad = ("EC", "DECODE_ERROR");
    if !r.is_next(SEQUENCE) {
        return Curve::by_oid(r.takes(NAME).ok_or(bad)?.0).ok_or(NO_CURVE);
    }
    // The field's prime, a and b, a point and the order.
    let parts = |r: &mut Reader| {
        let mut all = r.takes(SEQUENCE)?;
        (all.small()? == 1).then_some(())?;
        let mut field = all.takes(SEQUENCE)?;
        name_is(field.takes(NAME)?.0, &[1, 2, 840, 10045, 1, 1]).then_some(())?;
        let p = field.number().filter(|_| field.is_done())?;
        let mut curve = all.takes(SEQUENCE)?;
        let (a, b) = (from_bytes(curve.takes(BYTES)?.0), from_bytes(curve.takes(BYTES)?.0));
        if curve.is_next(BITS) {
            curve.takes(BITS)?;
        }
        let (base, order) = (all.takes(BYTES).filter(|_| curve.is_done())?.0.to_vec(), all.number()?);
        let cofactor = if all.is_next(NUMBER) { all.takes(NUMBER)?.0.to_vec() } else { vec![1] };
        all.is_done().then_some((p, a, b, base, order, cofactor))
    };
    let (p, a, b, base, order, cofactor) = parts(r).ok_or(bad)?;
    if cofactor != [1] {
        return Err(NO_CURVE);
    }
    let [4, base @ ..] = &base[..] else { return Err(("EC", "INVALID_FORM")) };
    if base.len() % 2 != 0 {
        return Err(bad);
    }
    let (x, y) = base.split_at(base.len() / 2);
    let g = (from_bytes(x), from_bytes(y));
    let is_it = |c: &Curve| c.order == order && c.p == p && c.a == a && c.b == b && c.g == g;
    (1..=curves::NAMED.len()).map(Curve::by_number).find(is_it).ok_or(NO_CURVE)
}

pub(crate) fn point_read(curve: &Curve, bytes: &[u8]) -> Result<(Limbs, Limbs), Why> {
    let size = bits(&curve.p).div_ceil(8);
    let is_over = |n: &[u8]| compared(&from_bytes(n), &curve.p) != Less;
    curve.read(bytes).ok_or((
        "EC",
        match bytes {
            [] => "BUFFER_TOO_SMALL",
            [4, both @ ..] if both.len() == 2 * size => match both.chunks(size).any(is_over) {
                true => "DECODE_ERROR",
                false => "POINT_IS_NOT_ON_CURVE",
            },
            [2 | 3, x @ ..] if x.len() == size && !is_over(x) => "INVALID_COMPRESSED_POINT",
            _ => "INVALID_ENCODING",
        },
    ))
}

pub(crate) fn secret_of(curve: &Curve, n: &Given, class: &'static str) -> Result<Limbs, Trouble> {
    if n.0 {
        return Err(wrong("BN", "NEGATIVE_NUMBER", class));
    }
    if compared(&n.1, &curve.order) != Less {
        return Err(wrong("EC", "INVALID_SCALAR", class));
    }
    if n.1.is_empty() {
        return Err(wrong("EC", "INVALID_PRIVATE_KEY", class));
    }
    Ok(n.1.clone())
}

pub(crate) fn point_of(curve: &Curve, x: &Given, y: &Given) -> Result<(Limbs, Limbs), Trouble> {
    for n in [x, y] {
        if n.0 || compared(&n.1, &curve.p) != Less {
            return Err(wrong("EC", "COORDINATES_OUT_OF_RANGE", ELSE));
        }
    }
    let point = (x.1.clone(), y.1.clone());
    curve.has(&point).then_some(point).ok_or_else(|| wrong("EC", "POINT_IS_NOT_ON_CURVE", ELSE))
}
