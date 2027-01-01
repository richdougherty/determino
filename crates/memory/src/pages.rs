//! The bytes of a process's own memory, in pages that copies share until one of them stores to a page. A copy of a world
//! costs a count for each page, not the bytes; whoever stores first to a shared page gets its own copy of that page.
//! The bytes are those a plain vector would hold: this only says how they are kept.

use serde::de::Error;
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::collections::BTreeMap;
use std::sync::{Arc, OnceLock};

pub const SIZE: usize = 4096;

/// Its page, and where in that it is. An address has more bits than an index where determino itself runs with 32.
#[inline]
fn split(at: u64) -> (usize, usize) {
    ((at / SIZE as u64) as usize, (at % SIZE as u64) as usize)
}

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
    len: u64,
}

impl Pages {
    pub fn of(bytes: &[u8]) -> Pages {
        let mut pages = Pages::default();
        pages.put(0, bytes);
        pages
    }

    pub fn len(&self) -> u64 {
        self.len
    }

    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// The bytes from there to the end of their page, or of all; none if it is past the end of all.
    #[inline]
    pub fn from(&self, at: u64) -> Option<&[u8]> {
        if at >= self.len {
            return (at == self.len).then_some(&[]);
        }
        let (page, within) = split(at);
        let left = (self.len - at).min((SIZE - within) as u64) as usize;
        Some(&self.pages[page][within..within + left])
    }

    #[inline]
    pub fn byte(&self, at: u64) -> Option<u8> {
        let (page, within) = split(at);
        (at < self.len).then(|| self.pages[page][within])
    }

    /// Stores them there; what lies between the end and there becomes nought.
    #[inline]
    pub fn put(&mut self, at: u64, bytes: &[u8]) {
        let to = at + bytes.len() as u64;
        if to > self.len {
            self.pages.resize(to.div_ceil(SIZE as u64) as usize, nought().clone());
            self.len = to;
        }
        let (mut at, mut bytes) = (at, bytes);
        while !bytes.is_empty() {
            let (page, within) = split(at);
            let (now, rest) = bytes.split_at(bytes.len().min(SIZE - within));
            Arc::make_mut(&mut self.pages[page])[within..within + now.len()].copy_from_slice(now);
            (at, bytes) = (at + now.len() as u64, rest);
        }
    }

    /// Makes whole pages nought again, which then take no room.
    pub fn clear(&mut self, from: u64, to: u64) {
        debug_assert!(split(from).1 == 0 && split(to).1 == 0);
        let pages = self.pages.iter_mut().take(split(to).0).skip(split(from).0);
        pages.filter(|p| !Arc::ptr_eq(p, nought())).for_each(|p| *p = nought().clone());
    }

    /// So many bytes it really takes: those of the pages that somebody stored to.
    pub fn taken(&self) -> u64 {
        (self.pages.iter().filter(|p| !Arc::ptr_eq(p, nought())).count() * SIZE) as u64
    }

    /// The first byte from there on that isn't nought.
    pub fn written(&self, from: u64) -> Option<u64> {
        let mut at = from;
        while at < self.len {
            let page = &self.pages[split(at).0];
            let rest = self.from(at)?;
            if !Arc::ptr_eq(page, nought()) {
                if let Some(n) = rest.iter().position(|b| *b != 0) {
                    return Some(at + n as u64);
                }
            }
            at += rest.len() as u64;
        }
        None
    }

    /// Whether both hold the same from `from` up to `to`, which are in one page and within both.
    pub fn is_same(&self, other: &Pages, from: u64, to: u64) -> bool {
        let (page, long) = (split(from).0, (to - from) as usize);
        Arc::ptr_eq(&self.pages[page], &other.pages[page])
            || self.from(from).map(|b| &b[..long]) == other.from(from).map(|b| &b[..long])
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

/// What is written of them: the pages that aren't all nought, each by its number.
#[derive(Serialize, Deserialize)]
#[serde(rename = "Pages")]
struct Written<P> {
    bytes: u64,
    pages: BTreeMap<usize, P>,
}

impl Serialize for Pages {
    fn serialize<S: Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
        let all = (0..).zip(&self.pages).filter(|(_, p)| !Arc::ptr_eq(p, nought()) && p.iter().any(|b| *b != 0));
        Written { bytes: self.len, pages: all.map(|(n, p)| (n, &p[..])).collect() }.serialize(s)
    }
}

/// More than any process here has.
const MOST_WRITTEN: u64 = 1 << 38;

impl<'d> Deserialize<'d> for Pages {
    fn deserialize<D: Deserializer<'d>>(d: D) -> Result<Pages, D::Error> {
        let all = Written::<Vec<u8>>::deserialize(d)?;
        // What a damaged file says isn't worth running out of memory for.
        if all.bytes > MOST_WRITTEN {
            return Err(D::Error::custom(format!("memory of {} bytes", all.bytes)));
        }
        let count = all.bytes.div_ceil(SIZE as u64) as usize;
        let mut pages = Pages { pages: vec![nought().clone(); count], len: all.bytes };
        for (n, bytes) in all.pages {
            let page = bytes.try_into().map(Arc::new).ok().filter(|_| n < count);
            pages.pages[n] = page.ok_or_else(|| D::Error::custom(format!("page {n} of {count}")))?;
        }
        Ok(pages)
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
            pages.put(at as u64, &bytes);
            if at + bytes.len() > plain.len() {
                plain.resize(at + bytes.len(), 0);
            }
            plain[at..at + bytes.len()].copy_from_slice(&bytes);
            if round % 113 == 5 {
                let to = (page * SIZE).min(plain.len() / SIZE * SIZE);
                pages.clear(SIZE.min(to) as u64, to as u64);
                plain[SIZE.min(to)..to].fill(0);
            }
            assert_eq!(pages.len(), plain.len() as u64);
            let asked = next(plain.len() as u64 + 20) as usize;
            let got = pages.from(asked as u64);
            assert_eq!(got.is_some(), plain.get(asked..).is_some(), "at {asked}");
            assert!(got.is_none_or(|g| plain[asked..].starts_with(g) && (!g.is_empty() || asked == plain.len())));
            assert_eq!(pages.byte(asked as u64), plain.get(asked).copied());
            assert_eq!(
                pages.written(asked as u64),
                plain.iter().skip(asked).position(|b| *b != 0).map(|n| (asked + n) as u64)
            );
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
        const PAGE: u64 = SIZE as u64;
        let mut first = Pages::default();
        first.put(0, &[1; 3 * SIZE]);
        let mut second = first.clone();
        second.put(PAGE + 5, &[2]);
        let shared = |n: usize| Arc::ptr_eq(&first.pages[n], &second.pages[n]);
        assert_eq!([shared(0), shared(1), shared(2)], [true, false, true]);
        assert_eq!((first.byte(PAGE + 5), second.byte(PAGE + 5)), (Some(1), Some(2)));
        assert!(first.is_same(&second, 0, PAGE) && !first.is_same(&second, PAGE, 2 * PAGE));
        // Room that was only made is one page of noughts for all.
        first.put(100 * PAGE, &[1]);
        assert!(Arc::ptr_eq(&first.pages[50], nought()) && first.written(3 * PAGE) == Some(100 * PAGE));
    }

    #[test]
    fn what_is_written_is_read_again_and_pages_of_noughts_take_no_room_there() {
        let plain: Vec<u8> = (0..SIZE + 10).map(|n| n as u8).collect();
        let mut pages = Pages::of(&plain[..]);
        pages.put(1 << 30, &[1, 2]);
        let written = serde_json::to_string(&pages).unwrap();
        assert!(written.len() < 5 * 3 * SIZE, "pages of noughts are written: {} bytes", written.len());
        assert_eq!(serde_json::from_str::<Pages>(&written).unwrap(), pages);
        for wrong in ["[1,2,3]", "[5000,[[2,[1]]]]", "[5000,[[0,[1]]]]", "[1152921504606846976,[]]"] {
            assert!(serde_json::from_str::<Pages>(wrong).is_err(), "{wrong}");
        }
    }
}
