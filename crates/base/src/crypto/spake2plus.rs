//! Keys from a password that only one side knows as it is (SPAKE2+, RFC 9383), over P-256 with SHA-256: who proves it, and who
//! verifies that by what was registered.

use super::big::{difference, from_bytes, rest, to_bytes, Limbs};
use super::ciphers::scrypt;
use super::curves::{Curve, Point};
use super::digests::{hmac, Kind};

pub const SHARE_SIZE: usize = 65;
pub const CONFIRM_SIZE: usize = 32;

/// The RFC's points M and N, one for each side.
const M: [u8; 33] = point("886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f", 2);
const N: [u8; 33] = point("d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49", 3);

const fn point(x: &str, sign: u8) -> [u8; 33] {
    const fn digit(c: u8) -> u8 {
        if c >= b'a' {
            c - b'a' + 10
        } else {
            c - b'0'
        }
    }
    let (x, mut all, mut i) = (x.as_bytes(), [sign; 33], 0);
    while i < 32 {
        all[i + 1] = digit(x[2 * i]) << 4 | digit(x[2 * i + 1]);
        i += 1;
    }
    all
}

/// What the sides agree on beforehand.
#[derive(Clone, Copy)]
pub struct Between<'a> {
    pub context: &'a [u8],
    pub prover: &'a [u8],
    pub verifier: &'a [u8],
}

/// What becomes of a password: two numbers for the prover, of which the verifier has the first, and a point in the second's
/// place.
pub struct Registered {
    pub w0: Vec<u8>,
    pub w1: Vec<u8>,
    pub record: Vec<u8>,
}

/// What a side can't go on by: a share of another size, no point, one that leaves nothing without the password's part, and
/// a confirmation by who doesn't know it.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Wrong {
    Size,
    Point,
    Nowhere,
    Guess,
}

pub fn curve() -> Curve {
    Curve::named("prime256v1").expect("one of them")
}

fn sized(all: &[&[u8]]) -> Vec<u8> {
    all.iter().flat_map(|one| [&(one.len() as u64).to_le_bytes()[..], one].concat()).collect()
}

pub fn registers(password: &[u8], prover: &[u8], verifier: &[u8]) -> Registered {
    let curve = curve();
    let all = scrypt(&sized(&[password, prover, verifier]), &[], 1 << 15, 8, 1, 80);
    let [w0, w1] = [&all[..40], &all[40..]].map(|half| rest(&from_bytes(half), &curve.order));
    let record = curve.written(&curve.generated(&w1).expect("no password gives 0"));
    let [w0, w1] = [w0, w1].map(|w| to_bytes(&w, 32).expect("less than the order"));
    Registered { w0, w1, record }
}

/// Blinds a number drawn for this once with the password's first one.
fn share(curve: &Curve, by: &[u8; 33], w0: &[u8], drawn: &[u32]) -> Point {
    let blind = curve.multiplied(&from_bytes(w0), &curve.read(by));
    curve.both(&curve.generated(drawn), &blind)
}

pub fn share_of_prover(w0: &[u8], drawn: &[u32]) -> Vec<u8> {
    let curve = curve();
    curve.written(&share(&curve, &M, w0, drawn).expect("a drawn one"))
}

/// The other's share without the password's part.
fn bared(curve: &Curve, sent: &(Limbs, Limbs), by: &[u8; 33], w0: &[u8]) -> Point {
    let blind = curve.multiplied(&from_bytes(w0), &curve.read(by));
    let minus = blind.map(|(x, y)| (x, rest(&difference(&curve.p, &y), &curve.p)));
    curve.both(&Some(sent.clone()), &minus)
}

/// Of what both said and have: what the verifier confirms with, and the secret.
fn agreed(between: &Between, shares: [&[u8]; 2], z: &[u8], v: &[u8], w0: &[u8]) -> (Vec<u8>, Vec<u8>) {
    let curve = curve();
    let [m, n] = [M, N].map(|p| curve.written(&curve.read(&p).expect("on the curve")));
    let Between { context, prover, verifier } = between;
    let all = sized(&[context, prover, verifier, &m, &n, shares[0], shares[1], z, v, w0]);
    let key = hmac(Kind::Sha256, &[], &[&Kind::Sha256.of(&all)]);
    let first = hmac(Kind::Sha256, &key, &[b"ConfirmationKeys", &[1]]);
    let second = hmac(Kind::Sha256, &key, &[&first, b"ConfirmationKeys", &[2]]);
    let confirms = hmac(Kind::Sha256, &second, &[shares[0]]);
    (confirms, hmac(Kind::Sha256, &key, &[b"SharedKey", &[1]]))
}

/// The secret, if the verifier has shown that it knows it.
pub fn proves(
    between: &Between,
    [w0, w1]: [&[u8]; 2],
    drawn: &[u32],
    sent: &[u8],
    confirms: &[u8],
) -> Result<Vec<u8>, Wrong> {
    let curve = curve();
    let other = curve.read(sent).filter(|_| sent[0] == 4).ok_or(Wrong::Point)?;
    let bare = bared(&curve, &other, &N, w0);
    let [z, v] = [drawn, &from_bytes(w1)].map(|n| curve.multiplied(n, &bare).map(|p| curve.written(&p)));
    let (z, v) = z.zip(v).ok_or(Wrong::Nowhere)?;
    let (made, secret) = agreed(between, [&share_of_prover(w0, drawn), sent], &z, &v, w0);
    if made == confirms {
        Ok(secret)
    } else {
        Err(Wrong::Guess)
    }
}

/// What the verifier answers, its share and what confirms it, and the secret.
pub fn verifies(
    between: &Between,
    w0: &[u8],
    record: &[u8],
    drawn: &[u32],
    sent: &[u8],
) -> Result<(Vec<u8>, Vec<u8>), Wrong> {
    let curve = curve();
    if sent.len() != SHARE_SIZE {
        return Err(Wrong::Size);
    }
    let other = curve.read(sent).filter(|_| sent[0] == 4).ok_or(Wrong::Point)?;
    let own = curve.written(&share(&curve, &N, w0, drawn).expect("a drawn one"));
    let z = curve.multiplied(drawn, &bared(&curve, &other, &M, w0)).ok_or(Wrong::Nowhere)?;
    let v = curve.multiplied(drawn, &curve.read(record)).expect("a point of the curve");
    let (confirms, secret) = agreed(between, [sent, &own], &curve.written(&z), &curve.written(&v), w0);
    Ok(([own, confirms].concat(), secret))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn bytes(hex: &str) -> Vec<u8> {
        (0..hex.len() / 2).map(|i| u8::from_str_radix(&hex[2 * i..2 * i + 2], 16).expect("digits")).collect()
    }

    const BETWEEN: Between = Between { context: b"about", prover: b"client", verifier: b"server" };

    #[test]
    fn both_come_to_the_same_secret_by_the_same_password_only() {
        let (right, wrong) = (registers(b"a word", b"client", b"server"), registers(b"a ward", b"client", b"server"));
        let (x, y) = (from_bytes(&[7; 32]), from_bytes(&[9; 32]));
        let sent = share_of_prover(&right.w0, &x);
        let (answer, secret) = verifies(&BETWEEN, &right.w0, &right.record, &y, &sent).expect("a share");
        let (share, confirms) = answer.split_at(SHARE_SIZE);
        assert_eq!(proves(&BETWEEN, [&right.w0, &right.w1], &x, share, confirms), Ok(secret));
        assert_eq!(proves(&BETWEEN, [&right.w0, &wrong.w1], &x, share, confirms), Err(Wrong::Guess));
        assert_eq!(proves(&BETWEEN, [&right.w0, &right.w1], &x, &[4; 65], confirms), Err(Wrong::Point));
        let other = Between { context: b"above", ..BETWEEN };
        assert_eq!(proves(&other, [&right.w0, &right.w1], &x, share, confirms), Err(Wrong::Guess));
    }

    #[test]
    fn what_is_no_share_is_told_apart() {
        let all = registers(b"", b"", b"");
        let y = from_bytes(&[9; 32]);
        let verifies = |sent: &[u8]| verifies(&BETWEEN, &all.w0, &all.record, &y, sent).expect_err("no share");
        assert_eq!(verifies(&[4; 64]), Wrong::Size);
        assert_eq!(verifies(&[4; 65]), Wrong::Point);
        // That of someone who drew 0.
        let curve = curve();
        let blind = curve.multiplied(&from_bytes(&all.w0), &curve.read(&M)).expect("a point");
        assert_eq!(verifies(&curve.written(&blind)), Wrong::Nowhere);
    }

    #[test]
    fn the_points_are_on_the_curve() {
        let y = bytes("5ff355163e43ce224e0b0e65ff02ac8e5c7be09419c785e0ca547d55a12e2d20");
        assert_eq!(curve().written(&curve().read(&M).expect("M"))[33..], y);
        assert!(curve().read(&N).is_some());
    }
}
