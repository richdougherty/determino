//! RSA (RFC 8017): keys, what they do with a number, and what is put around a text. Plain arithmetic, as nothing here is a
//! secret. What goes wrong has the name that BoringSSL gives it.

use crate::crypto::big::{
    bit, bits, common_divisor, compared, difference, divided, from_bytes, inverse, is_prime, less, power, product,
    rest, sum, to_bytes, Limbs,
};
use crate::crypto::der::{item, name, number, Reader, BYTES, NULL, SEQUENCE};
use crate::crypto::digests::{Kind, Stream};
use serde::{Deserialize, Serialize};
use std::cmp::Ordering::Less;

pub type Wrong = &'static str;

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Key {
    pub n: Limbs,
    pub e: Option<Limbs>,
    pub d: Option<Limbs>,
    /// Both primes.
    pub primes: Option<[Limbs; 2]>,
    /// What is left of d by each prime less one, and the second's inverse by the first.
    pub parts: Option<[Limbs; 3]>,
}

/// What stands around the text.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Padding {
    Pkcs1,
    None,
    /// One that isn't for this.
    Unknown,
}

impl Key {
    /// How many bytes its numbers take.
    pub fn size(&self) -> usize {
        bits(&self.n).div_ceil(8)
    }

    pub fn checks(&self) -> Result<(), Wrong> {
        let (size, is_odd) = (bits(&self.n), |n: &Limbs| bit(n, 0));
        if size > 16384 {
            return Err("MODULUS_TOO_LARGE");
        }
        if size < 512 {
            return Err("KEY_SIZE_TOO_SMALL");
        }
        if !is_odd(&self.n) {
            return Err("BAD_RSA_PARAMETERS");
        }
        if self.e.as_ref().is_some_and(|e| !(2..=33).contains(&bits(e)) || !is_odd(e)) {
            return Err("BAD_E_VALUE");
        }
        let Some(d) = &self.d else { return Ok(()) };
        if compared(d, &self.n) != Less {
            return Err("D_OUT_OF_RANGE");
        }
        let Some([p, q]) = &self.primes else { return Ok(()) };
        if product(p, q) != self.n || p[..] == [1] || q[..] == [1] {
            return Err("N_NOT_EQUAL_P_Q");
        }
        let e = self.e.as_deref().unwrap_or(&[]);
        let (pp, qq) = (difference(p, &[1]), difference(q, &[1]));
        let is_one = |a: &[u32], b: &[u32], by: &[u32]| compared(b, by) == Less && rest(&product(a, b), by) == [1];
        if [&pp, &qq].iter().any(|by| rest(&product(d, e), by) != [1]) {
            return Err("D_E_NOT_CONGRUENT_TO_1");
        }
        let Some([dp, dq, back]) = &self.parts else { return Ok(()) };
        if !is_one(e, dp, &pp) || !is_one(e, dq, &qq) || !is_one(q, back, p) {
            return Err("CRT_VALUES_INCORRECT");
        }
        Ok(())
    }

    /// Of as many bits as are wanted, a multiple of 128.
    pub fn new(size: usize, e: &[u32], random: &mut Stream) -> Result<Key, Wrong> {
        if size > 16384 {
            return Err("MODULUS_TOO_LARGE");
        }
        let size = size / 128 * 128;
        if size < 512 {
            return Err("KEY_SIZE_TOO_SMALL");
        }
        if bits(e) > 32 || matches!(e, [] | [1]) || !bit(e, 0) {
            return Err("BAD_E_VALUE");
        }
        let half = size / 2;
        let limit = half * if e == [3] { 8 } else { 5 };
        let mut prime = |other: Option<&Limbs>| {
            for _ in 0..limit {
                let mut all = random.takes(half / 8);
                // So that the product has all its bits.
                all[0] |= 0xc0;
                all[half / 8 - 1] |= 1;
                let n = from_bytes(&all);
                let apart = other.map(|o| if compared(o, &n) == Less { difference(&n, o) } else { difference(o, &n) });
                if apart.is_some_and(|a| bits(&a) <= half - 100) || common_divisor(&difference(&n, &[1]), e) != [1] {
                    continue;
                }
                let with: Vec<_> = (0..8).map(|_| sum(&from_bytes(&random.takes(half / 8 - 1)), &[2])).collect();
                if is_prime(&n, &with) {
                    return Ok(n);
                }
            }
            Err("TOO_MANY_ITERATIONS")
        };
        loop {
            let (mut p, mut q) = (prime(None)?, vec![]);
            q.extend(prime(Some(&p))?);
            if compared(&p, &q) == Less {
                std::mem::swap(&mut p, &mut q);
            }
            let (pp, qq) = (difference(&p, &[1]), difference(&q, &[1]));
            let all = divided(&product(&pp, &qq), &common_divisor(&pp, &qq)).expect("not 0").0;
            let Some(d) = inverse(e, &all).filter(|d| bits(d) > half) else { continue };
            let parts = [rest(&d, &pp), rest(&d, &qq), inverse(&q, &p).expect("another prime")];
            let key =
                Key { n: product(&p, &q), e: Some(e.into()), d: Some(d), primes: Some([p, q]), parts: Some(parts) };
            return key.checks().map(|()| key);
        }
    }

    /// From what stands in a key of PKCS #1. Nothing may stand behind.
    pub fn read(bytes: &[u8], is_private: bool) -> Option<Key> {
        Key::read_or_why(bytes, is_private).ok()
    }

    /// The same, or the part of BoringSSL that finds something wrong first, and what.
    pub fn read_or_why(bytes: &[u8], is_private: bool) -> Result<Key, (&'static str, Wrong)> {
        let bad = ("RSA", "BAD_ENCODING");
        let mut all = Reader(bytes);
        let mut r = all.takes(SEQUENCE).ok_or(bad)?;
        if is_private && r.small().ok_or(bad)? != 0 {
            return Err(("RSA", "BAD_VERSION"));
        }
        let mut next = || r.number_or_why().map_err(|e| ("BN", e));
        let mut key = Key { n: next()?, e: Some(next()?), ..Key::default() };
        if is_private {
            key.d = Some(next()?);
            key.primes = Some([next()?, next()?]);
            key.parts = Some([next()?, next()?, next()?]);
        }
        if !r.is_done() {
            return Err(bad);
        }
        key.checks().map_err(|e| ("RSA", e))?;
        if all.is_done() {
            Ok(key)
        } else {
            Err(bad)
        }
    }

    /// The reverse. Nothing if something is missing.
    pub fn written(&self, is_private: bool) -> Option<Vec<u8>> {
        let mut all = if is_private { vec![&[][..]] } else { vec![] };
        all.extend([&self.n[..], self.e.as_ref()?]);
        if is_private {
            all.push(self.d.as_ref()?);
            all.extend(self.primes.as_ref()?.iter().map(|n| &n[..]));
            all.extend(self.parts.as_ref()?.iter().map(|n| &n[..]));
        }
        let all: Vec<_> = all.into_iter().map(number).collect();
        Some(item(SEQUENCE, &all.iter().map(|n| &n[..]).collect::<Vec<_>>()))
    }

    fn goes(&self, bytes: &[u8], by: impl Fn(&[u32]) -> Limbs) -> Result<Vec<u8>, Wrong> {
        let n = from_bytes(bytes);
        if compared(&n, &self.n) != Less {
            return Err("DATA_TOO_LARGE_FOR_MODULUS");
        }
        Ok(to_bytes(&by(&n), self.size()).expect("less than n"))
    }

    fn with_public(&self, bytes: &[u8]) -> Result<Vec<u8>, Wrong> {
        let e = self.e.as_ref().ok_or("VALUE_MISSING")?;
        self.goes(bytes, |n| power(n, e, &self.n).expect("not by nought"))
    }

    fn with_private(&self, bytes: &[u8]) -> Result<Vec<u8>, Wrong> {
        let d = self.d.as_ref().ok_or("VALUE_MISSING")?;
        let to = |n: &[u32], e: &[u32], by: &[u32]| power(n, e, by).expect("not by nought");
        self.goes(bytes, |n| match (&self.primes, &self.parts) {
            (Some([p, q]), Some([dp, dq, back])) => {
                let (a, b) = (to(n, dp, p), to(n, dq, q));
                let h = rest(&product(&less(&a, &rest(&b, p), p), back), p);
                sum(&b, &product(&h, q))
            }
            _ => to(n, d, &self.n),
        })
    }

    /// As many bytes as a number of it takes.
    fn is_whole(&self, bytes: &[u8]) -> Result<(), Wrong> {
        if bytes.len() == self.size() {
            Ok(())
        } else {
            Err("DATA_LEN_NOT_EQUAL_TO_MOD_LEN")
        }
    }

    /// With the key that is kept.
    pub fn signs_raw(&self, text: &[u8], padding: Padding) -> Result<Vec<u8>, Wrong> {
        let size = self.size();
        let all = match padding {
            Padding::None => whole(text, size)?,
            Padding::Unknown => return Err("UNKNOWN_PADDING_TYPE"),
            Padding::Pkcs1 if text.len() + 11 > size => return Err("DIGEST_TOO_BIG_FOR_RSA_KEY"),
            Padding::Pkcs1 => [&[0, 1], &vec![0xff; size - text.len() - 3][..], &[0], text].concat(),
        };
        self.with_private(&all)
    }

    /// What was in such a signature.
    pub fn verifies_raw(&self, signature: &[u8], padding: Padding) -> Result<Vec<u8>, Wrong> {
        self.is_whole(signature)?;
        let all = self.with_public(signature)?;
        match padding {
            Padding::None => return Ok(all),
            Padding::Unknown => return Err("UNKNOWN_PADDING_TYPE"),
            Padding::Pkcs1 => {}
        }
        let Some(held) = all.strip_prefix(&[0, 1]) else { return Err("BLOCK_TYPE_IS_NOT_01") };
        let filled = held.iter().take_while(|b| **b == 0xff).count();
        match held.get(filled) {
            None => Err("NULL_BEFORE_BLOCK_MISSING"),
            Some(0) if filled < 8 => Err("BAD_PAD_BYTE_COUNT"),
            Some(0) => Ok(held[filled + 1..].to_vec()),
            Some(_) => Err("BAD_FIXED_HEADER_DECRYPT"),
        }
    }

    pub fn enciphers(&self, text: &[u8], padding: Padding, random: &mut Stream) -> Result<Vec<u8>, Wrong> {
        let size = self.size();
        let all = match padding {
            Padding::None => whole(text, size)?,
            Padding::Unknown => return Err("UNKNOWN_PADDING_TYPE"),
            Padding::Pkcs1 if text.len() + 11 > size => return Err("DATA_TOO_LARGE_FOR_KEY_SIZE"),
            Padding::Pkcs1 => {
                let mut filled = vec![];
                while filled.len() < size - text.len() - 3 {
                    filled.extend(random.takes(1).iter().filter(|b| **b != 0));
                }
                [&[0, 2], &filled[..], &[0], text].concat()
            }
        };
        self.with_public(&all)
    }

    pub fn deciphers(&self, sent: &[u8], padding: Padding) -> Result<Vec<u8>, Wrong> {
        self.is_whole(sent)?;
        let all = self.with_private(sent)?;
        match padding {
            Padding::None => return Ok(all),
            Padding::Unknown => return Err("UNKNOWN_PADDING_TYPE"),
            Padding::Pkcs1 => {}
        }
        let held = all
            .strip_prefix(&[0, 2])
            .and_then(|h| h.iter().position(|b| *b == 0).filter(|n| *n >= 8).map(|n| &h[n + 1..]));
        Ok(held.ok_or("PKCS_DECODING_ERROR")?.to_vec())
    }

    /// A digest with its kind, as PKCS #1 has it.
    pub fn signs(&self, kind: Kind, digest: &[u8]) -> Result<Vec<u8>, Wrong> {
        self.signs_raw(&with_kind(kind, digest), Padding::Pkcs1)
    }

    pub fn verifies(&self, kind: Kind, digest: &[u8], signature: &[u8]) -> bool {
        self.verified(kind, digest, signature).is_ok()
    }

    /// The same, or what is wrong with it.
    pub fn verified(&self, kind: Kind, digest: &[u8], signature: &[u8]) -> Result<(), Wrong> {
        let is_it = self.verifies_raw(signature, Padding::Pkcs1)? == with_kind(kind, digest);
        is_it.then_some(()).ok_or("BAD_SIGNATURE")
    }

    /// OAEP: a digest for the label, and one that makes the masks.
    pub fn enciphers_oaep(
        &self,
        text: &[u8],
        kinds: [Kind; 2],
        label: &[u8],
        random: &mut Stream,
    ) -> Result<Vec<u8>, Wrong> {
        let (size, n) = (self.size(), kinds[0].size());
        if size < 2 * n + 2 {
            return Err("KEY_SIZE_TOO_SMALL");
        }
        if text.len() > size - 2 * n - 2 {
            return Err("DATA_TOO_LARGE_FOR_KEY_SIZE");
        }
        let mut seed = random.takes(n);
        let mut block = kinds[0].of(label);
        block.resize(size - n - 2 - text.len(), 0);
        block.push(1);
        block.extend(text);
        masks(&mut block, kinds[1], &seed);
        masks(&mut seed, kinds[1], &block);
        self.with_public(&[&[0], &seed[..], &block].concat())
    }

    pub fn deciphers_oaep(&self, sent: &[u8], kinds: [Kind; 2], label: &[u8]) -> Result<Vec<u8>, Wrong> {
        self.is_whole(sent)?;
        Key::held_in_oaep(&self.with_private(sent)?, kinds, label)
    }

    /// What was padded so, once it is deciphered.
    pub fn held_in_oaep(all: &[u8], kinds: [Kind; 2], label: &[u8]) -> Result<Vec<u8>, Wrong> {
        const WRONG: Wrong = "OAEP_DECODING_ERROR";
        let n = kinds[0].size();
        if all.len() < 2 * n + 2 {
            return Err(WRONG);
        }
        let (mut seed, mut block) = (all[1..=n].to_vec(), all[n + 1..].to_vec());
        masks(&mut seed, kinds[1], &block);
        masks(&mut block, kinds[1], &seed);
        let (found, held) = block.split_at(n);
        let begins = held.iter().position(|b| *b != 0).filter(|i| held[*i] == 1);
        match begins {
            Some(i) if all[0] == 0 && *found == kinds[0].of(label) => Ok(held[i + 1..].to_vec()),
            _ => Err(WRONG),
        }
    }

    /// PSS: a digest of the first kind, and one that makes the mask. The salt's size, or -1 for the digest's, or -2 for the
    /// most that there is room for.
    pub fn signs_pss(&self, digest: &[u8], kinds: [Kind; 2], salt: i32, random: &mut Stream) -> Result<Vec<u8>, Wrong> {
        self.with_private(&self.padded_pss(digest, kinds, salt, random)?)
    }

    /// What is to be enciphered for such a signature.
    pub fn padded_pss(
        &self,
        digest: &[u8],
        kinds: [Kind; 2],
        salt: i32,
        random: &mut Stream,
    ) -> Result<Vec<u8>, Wrong> {
        let (free, n) = (bits(&self.n) - 1, kinds[0].size());
        let size = free.div_ceil(8);
        let most = size.checked_sub(n + 2).ok_or("DATA_TOO_LARGE_FOR_KEY_SIZE")?;
        let salt = match salt {
            -1 => n,
            -2 => most,
            _ => usize::try_from(salt).map_err(|_| "SLEN_CHECK_FAILED")?,
        };
        if salt > most {
            return Err("DATA_TOO_LARGE_FOR_KEY_SIZE");
        }
        let salt = random.takes(salt);
        let sum = kinds[0].of(&[&[0; 8], digest, &salt].concat());
        let mut block = vec![0; most - salt.len()];
        block.push(1);
        block.extend(&salt);
        masks(&mut block, kinds[1], &sum);
        block[0] &= 0xff >> (size * 8 - free);
        Ok([&vec![0; self.size() - size][..], &block, &sum, &[0xbc]].concat())
    }

    pub fn verifies_pss(&self, digest: &[u8], kinds: [Kind; 2], salt: i32, signature: &[u8]) -> bool {
        self.verified_pss(digest, kinds, salt, signature).is_ok()
    }

    /// The same, or what is wrong with it.
    pub fn verified_pss(&self, digest: &[u8], kinds: [Kind; 2], salt: i32, signature: &[u8]) -> Result<(), Wrong> {
        let all = self.verifies_raw(signature, Padding::None)?;
        let (free, n) = (bits(&self.n) - 1, kinds[0].size());
        let salt = if salt == -1 { n as i32 } else { salt };
        let size = free.div_ceil(8);
        let (front, all) = all.split_at(self.size() - size);
        let above = 0xffu8.checked_shl((8 - (size * 8 - free)) as u32).unwrap_or(0);
        if front.iter().any(|b| *b != 0) || all[0] & above != 0 {
            return Err("FIRST_OCTET_INVALID");
        }
        if size < n + 2 + salt.max(0) as usize {
            return Err("DATA_TOO_LARGE");
        }
        if all[size - 1] != 0xbc {
            return Err("LAST_OCTET_INVALID");
        }
        let (mut block, sum) = (all[..size - n - 1].to_vec(), &all[size - n - 1..size - 1]);
        masks(&mut block, kinds[1], sum);
        block[0] &= !above;
        let begins = block.iter().position(|b| *b != 0).filter(|i| block[*i] == 1);
        let found = &block[begins.ok_or("SLEN_RECOVERY_FAILED")? + 1..];
        if salt != -2 && found.len() as i32 != salt {
            return Err("SLEN_CHECK_FAILED");
        }
        (*sum == kinds[0].of(&[&[0; 8], digest, found].concat())).then_some(()).ok_or("BAD_SIGNATURE")
    }
}

fn whole(text: &[u8], size: usize) -> Result<Vec<u8>, Wrong> {
    match text.len().cmp(&size) {
        std::cmp::Ordering::Less => Err("DATA_TOO_SMALL"),
        std::cmp::Ordering::Equal => Ok(text.to_vec()),
        std::cmp::Ordering::Greater => Err("DATA_TOO_LARGE_FOR_KEY_SIZE"),
    }
}

/// MGF1 over these.
fn masks(all: &mut [u8], kind: Kind, seed: &[u8]) {
    for (i, part) in (0u32..).zip(all.chunks_mut(kind.size())) {
        let mask = kind.of(&[seed, &i.to_be_bytes()].concat());
        part.iter_mut().zip(mask).for_each(|(b, m)| *b ^= m);
    }
}

/// The name of a digest in certificates.
pub fn name_of(kind: Kind) -> Vec<u8> {
    match kind {
        Kind::Md5 => name(&[1, 2, 840, 113549, 2, 5]),
        Kind::Sha1 => name(&[1, 3, 14, 3, 2, 26]),
        Kind::Sha224 | Kind::Sha256 | Kind::Sha384 | Kind::Sha512 => {
            let last = [4, 1, 2, 3][kind as usize - Kind::Sha224 as usize];
            name(&[2, 16, 840, 1, 101, 3, 4, 2, last])
        }
    }
}

/// A digest with its kind's name.
pub fn with_kind(kind: Kind, digest: &[u8]) -> Vec<u8> {
    let kind = item(SEQUENCE, &[&name_of(kind), &item(NULL, &[])]);
    item(SEQUENCE, &[&kind, &item(BYTES, &[digest])])
}

#[cfg(test)]
mod tests {
    use super::*;

    /// What one way makes, the other takes, and nothing else. Against OpenSSL this was compared for many keys.
    #[test]
    fn what_a_new_key_makes_it_takes_back() {
        let mut random = Stream::new(b"a seed");
        let key = Key::new(1024, &[65537], &mut random).unwrap();
        assert_eq!(bits(&key.n), 1024);
        assert_eq!(Key::read(&key.written(true).unwrap(), true), Some(key.clone()));
        let public = Key::read(&key.written(false).unwrap(), false).unwrap();
        let (digest, kinds) = (Kind::Sha256.of(b"text"), [Kind::Sha256, Kind::Sha1]);
        let signed = key.signs(Kind::Sha256, &digest).unwrap();
        assert!(public.verifies(Kind::Sha256, &digest, &signed) && !public.verifies(Kind::Sha1, &digest, &signed));
        let signed = key.signs_pss(&digest, kinds, -1, &mut random).unwrap();
        assert!(public.verifies_pss(&digest, kinds, -1, &signed) && !public.verifies_pss(&digest, kinds, 3, &signed));
        let mut sent = public.enciphers_oaep(b"text", kinds, b"label", &mut random).unwrap();
        assert_eq!(key.deciphers_oaep(&sent, kinds, b"label").unwrap(), b"text");
        sent[9] ^= 1;
        assert_eq!(key.deciphers_oaep(&sent, kinds, b"label"), Err("OAEP_DECODING_ERROR"));
        let sent = public.enciphers(b"text", Padding::Pkcs1, &mut random).unwrap();
        assert_eq!(key.deciphers(&sent, Padding::Pkcs1).unwrap(), b"text");
        assert_eq!(public.enciphers(&[1; 118], Padding::Pkcs1, &mut random), Err("DATA_TOO_LARGE_FOR_KEY_SIZE"));
        let other = Key { n: sum(&key.n, &[2]), ..key };
        assert_eq!(other.checks(), Err("N_NOT_EQUAL_P_Q"));
    }
}
