//! The bytes of a process's own memory, in pages that copies share until one of them stores to a page. A copy of a world
//! costs a count for each page, not the bytes; whoever stores first to a shared page gets its own copy of that page.
//! The bytes are those a plain vector would hold: this only says how they are kept.

use serde::ser::SerializeSeq;
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::sync::{Arc, OnceLock};

pub(crate) const SIZE: usize = 4096;

type Page = Arc<[u8; SIZE]>;

/// A page of noughts, which all pages are that nobody has stored to.
fn nought() -> &'static Page {
    static NOUGHT: OnceLock<Page> = OnceLock::new();
    NOUGHT.get_or_init(|| Arc::new([0; SIZE]))
}

#[derive(Clone, PartialEq, Eq, Default)]
pub struct Pages {
    pages: Vec<Page>,
    /// How many bytes there are. Whatever of the last page is past that is nought.
    len: usize,
}

impl Pages {
    pub fn of(bytes: &[u8]) -> Pages {
        let mut pages = Pages::default();
        pages.put(0, bytes);
        pages
    }

    pub fn len(&self) -> usize {
        self.len
    }

    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// The bytes from there to the end of their page, or of all; none if it is past the end of all.
    #[inline]
    pub fn from(&self, at: usize) -> Option<&[u8]> {
        if at >= self.len {
            return (at == self.len).then_some(&[]);
        }
        let (page, within) = (at / SIZE, at % SIZE);
        Some(&self.pages[page][within..SIZE.min(self.len - page * SIZE)])
    }

    #[inline]
    pub fn byte(&self, at: usize) -> Option<u8> {
        (at < self.len).then(|| self.pages[at / SIZE][at % SIZE])
    }

    /// Stores them there; what lies between the end and there becomes nought.
    #[inline]
    pub fn put(&mut self, at: usize, bytes: &[u8]) {
        let to = at + bytes.len();
        if to > self.len {
            self.pages.resize(to.div_ceil(SIZE), nought().clone());
            self.len = to;
        }
        let (mut at, mut bytes) = (at, bytes);
        while !bytes.is_empty() {
            let within = at % SIZE;
            let (now, rest) = bytes.split_at(bytes.len().min(SIZE - within));
            Arc::make_mut(&mut self.pages[at / SIZE])[within..within + now.len()].copy_from_slice(now);
            (at, bytes) = (at + now.len(), rest);
        }
    }

    /// The first byte from there on that isn't nought.
    pub fn written(&self, from: usize) -> Option<usize> {
        let mut at = from;
        while at < self.len {
            let page = &self.pages[at / SIZE];
            let rest = self.from(at)?;
            if !Arc::ptr_eq(page, nought()) {
                if let Some(n) = rest.iter().position(|b| *b != 0) {
                    return Some(at + n);
                }
            }
            at += rest.len();
        }
        None
    }

    /// Whether both hold the same from `from` up to `to`, which are in one page and within both.
    pub fn is_same(&self, other: &Pages, from: usize, to: usize) -> bool {
        Arc::ptr_eq(&self.pages[from / SIZE], &other.pages[from / SIZE])
            || self.from(from).map(|b| &b[..to - from]) == other.from(from).map(|b| &b[..to - from])
    }

    pub fn bytes(&self) -> impl Iterator<Item = u8> + '_ {
        (0..self.len).step_by(SIZE).flat_map(|at| self.from(at).unwrap_or(&[]).iter().copied())
    }
}

impl std::fmt::Debug for Pages {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        write!(f, "{} bytes", self.len)
    }
}

/// As a vector of bytes is written.
impl Serialize for Pages {
    fn serialize<S: Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
        let mut all = s.serialize_seq(Some(self.len))?;
        self.bytes().try_for_each(|b| all.serialize_element(&b))?;
        all.end()
    }
}

impl<'d> Deserialize<'d> for Pages {
    fn deserialize<D: Deserializer<'d>>(d: D) -> Result<Pages, D::Error> {
        Ok(Pages::of(&Vec::<u8>::deserialize(d)?[..]))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Each store and each question in turn to pages and to a plain vector, with copies taken on the way.
    #[test]
    fn pages_hold_what_a_vector_holds_and_a_copy_keeps_what_it_had() {
        let (mut pages, mut plain) = (Pages::default(), Vec::<u8>::new());
        let mut copies = vec![];
        let mut seed = 7u64;
        let mut next = |most: u64| {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            (seed >> 33) % most
        };
        for round in 0..2000 {
            // Near the ends of pages most of all, and now and then far out.
            let page = if round % 97 == 0 { next(40) } else { next(4) } as usize;
            let at = page * SIZE + [0, 1, SIZE - 9, SIZE - 8, SIZE - 1, next(SIZE as u64) as usize][next(6) as usize];
            let bytes: Vec<u8> = (0..[1, 2, 4, 8, 8, 5000][next(6) as usize]).map(|_| next(256) as u8).collect();
            pages.put(at, &bytes);
            if at + bytes.len() > plain.len() {
                plain.resize(at + bytes.len(), 0);
            }
            plain[at..at + bytes.len()].copy_from_slice(&bytes);
            assert_eq!(pages.len(), plain.len());
            let asked = next(plain.len() as u64 + 20) as usize;
            let got = pages.from(asked);
            assert_eq!(got.is_some(), plain.get(asked..).is_some(), "at {asked}");
            assert!(got.is_none_or(|g| plain[asked..].starts_with(g) && (!g.is_empty() || asked == plain.len())));
            assert_eq!(pages.byte(asked), plain.get(asked).copied());
            assert_eq!(pages.written(asked), plain.iter().skip(asked).position(|b| *b != 0).map(|n| asked + n));
            if round % 100 == 0 {
                copies.push((pages.clone(), plain.clone()));
            }
        }
        assert!(pages.bytes().eq(plain.iter().copied()));
        assert_eq!(pages, Pages::of(&plain[..]));
        for (kept, plain) in copies {
            assert!(kept.bytes().eq(plain.iter().copied()), "a copy changed with what was stored after it");
        }
    }

    #[test]
    fn a_copy_shares_its_pages_until_one_is_stored_to() {
        let mut first = Pages::default();
        first.put(0, &[1; 3 * SIZE]);
        let mut second = first.clone();
        second.put(SIZE + 5, &[2]);
        let shared = |n: usize| Arc::ptr_eq(&first.pages[n], &second.pages[n]);
        assert_eq!([shared(0), shared(1), shared(2)], [true, false, true]);
        assert_eq!((first.byte(SIZE + 5), second.byte(SIZE + 5)), (Some(1), Some(2)));
        assert!(first.is_same(&second, 0, SIZE) && !first.is_same(&second, SIZE, 2 * SIZE));
        // Room that was only made is one page of noughts for all.
        first.put(100 * SIZE, &[1]);
        assert!(Arc::ptr_eq(&first.pages[50], nought()) && first.written(3 * SIZE) == Some(100 * SIZE));
    }

    #[test]
    fn pages_are_written_and_read_as_a_vector_of_bytes_is() {
        let plain: Vec<u8> = (0..SIZE + 10).map(|n| n as u8).collect();
        let written = serde_json::to_string(&Pages::of(&plain[..])).unwrap();
        assert_eq!(written, serde_json::to_string(&plain).unwrap());
        assert_eq!(serde_json::from_str::<Pages>(&written).unwrap(), Pages::of(&plain[..]));
    }
}
