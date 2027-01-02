//! The keys of DSA, which the library only reads and writes.

use super::key::OF_DSA;
use crate::jvm::native::art::crypto::errors::{Why, BAD_KEY};
use determino_base::crypto::big::{bits, compared, power, Limbs};
use determino_base::crypto::der::{self, item, number, Reader, SEQUENCE};
use serde::{Deserialize, Serialize};
use std::cmp::Ordering::Less;

/// Whether it is between 0 and the other.
fn is_within(n: &Limbs, most: &Limbs) -> bool {
    !n.is_empty() && compared(n, most) == Less
}

/// Which this library only reads and writes.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct DsaKey {
    /// A prime, one that divides the one before it, and a number of that order.
    pub(super) parameters: [Limbs; 3],
    pub(super) public: Limbs,
    pub(super) secret: Option<Limbs>,
}

impl DsaKey {
    /// Whether the three numbers can be those of such a key.
    fn checked([p, q, g]: &[Limbs; 3]) -> Result<(), Why> {
        let is_odd = |n: &Limbs| n.first().is_some_and(|n| n & 1 == 1);
        let fits = is_odd(p) && is_odd(q) && is_within(q, p) && is_within(g, p);
        Err(match (fits, bits(q), bits(p)) {
            (false, ..) => ("DSA", "INVALID_PARAMETERS"),
            (_, 160 | 224 | 256, ..=10000) => return Ok(()),
            (_, 160 | 224 | 256, _) => ("DSA", "MODULUS_TOO_LARGE"),
            _ => ("DSA", "BAD_Q_VALUE"),
        })
    }

    pub(crate) fn read(which: &mut Reader, held: &mut Reader, is_secret: bool) -> Result<DsaKey, Why> {
        let bad = ("DSA", "DECODE_ERROR");
        let mut all = which.takes(SEQUENCE).ok_or(bad)?;
        let number = |r: &mut Reader| r.number_or_why().map_err(|e| ("BN", e));
        let parameters = [number(&mut all)?, number(&mut all)?, number(&mut all)?];
        all.is_done().then_some(()).ok_or(bad)?;
        DsaKey::checked(&parameters)?;
        which.is_done().then_some(()).ok_or(BAD_KEY)?;
        let n = number(held)?;
        held.is_done().then_some(()).ok_or(BAD_KEY)?;
        if !is_secret {
            return Ok(DsaKey { parameters, public: n, secret: None });
        }
        let [p, q, g] = &parameters;
        if !is_within(&n, q) {
            return Err(("DSA", "INVALID_PARAMETERS"));
        }
        let public = power(g, &n, p).expect("not by 0");
        Ok(DsaKey { parameters, public, secret: Some(n) })
    }

    /// All five numbers in one. Whether the public one goes with the other isn't looked at.
    pub(crate) fn read_old(all: &mut Reader) -> Option<DsaKey> {
        let mut all = all.takes(SEQUENCE)?;
        all.small().filter(|n| *n == 0)?;
        let parameters = [all.number()?, all.number()?, all.number()?];
        let (public, secret) = (all.number()?, all.number()?);
        DsaKey::checked(&parameters).ok()?;
        let fits = is_within(&public, &parameters[0]) && is_within(&secret, &parameters[1]);
        (fits && all.is_done()).then_some(DsaKey { parameters, public, secret: Some(secret) })
    }

    /// What names it, with its numbers.
    pub(crate) fn which(&self) -> Vec<u8> {
        let numbers = self.parameters.each_ref().map(|n| number(n));
        [der::name(&OF_DSA), item(SEQUENCE, &numbers.each_ref().map(|n| &n[..]))].concat()
    }
}
