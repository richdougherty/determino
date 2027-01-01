//! What a real system said, written down, and a system that says it again.
//!
//! What a machine asks for it asks in the same order each time, so an answer is found by its place. What comes by itself has its
//! place there too, and the clock with it: a run listens at the same places when it is done again, and each time is one entry.

use super::posix::*;
use crate::disk::Error;
use crate::net::sockets::Address;
use determino_base::random::mixed;
use serde::{Deserialize, Serialize};
use std::hash::{Hash, Hasher};
use std::sync::{Arc, Mutex};
use std::time::Duration;

/// What had come when the outside was looked at.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub(super) struct Came {
    /// After so many steps.
    step: u64,
    pub(super) arrives: bool,
    pub(super) clocks: (u64, i64),
    pub(super) events: Vec<Event>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
enum Entry {
    Came(Came),
    /// The answer to the question that has this sum.
    Told(u32, Told),
}

#[derive(Clone, Debug, Serialize, Deserialize)]
enum Told {
    Nothing,
    Number(u32),
    Count(u64),
    Two(u64, u64),
    Clocks(u64, i64),
    Bytes(#[serde(with = "bytes")] Vec<u8>),
    Names(Vec<String>),
    Stat(Stat),
    Bound(Number, Address),
    Child(Child),
    Error(Failed),
}

/// What an answer is written down as.
trait Tells: Sized {
    fn tells(&self) -> Told;
    fn told(t: Told) -> Option<Self>;
    /// In place of one that there isn't.
    fn none() -> Self;
}

macro_rules! tells {
    ($($what:ty: $said:pat => $as_told:expr, $told:pat => $as_said:expr, $none:expr;)*) => {$(
        impl Tells for $what {
            fn tells(&self) -> Told {
                match self.clone() { $said => $as_told }
            }
            fn told(t: Told) -> Option<Self> {
                if let $told = t { Some($as_said) } else { None }
            }
            fn none() -> Self {
                $none
            }
        }
    )*};
}

tells! {
    (): () => Told::Nothing, Told::Nothing => (), ();
    u32: n => Told::Number(n), Told::Number(n) => n, 0;
    u64: n => Told::Count(n), Told::Count(n) => n, 0;
    bool: b => Told::Count(b as u64), Told::Count(n) => n != 0, false;
    usize: n => Told::Count(n as u64), Told::Count(n) => n as usize, 0;
    (u64, u64): (a, b) => Told::Two(a, b), Told::Two(a, b) => (a, b), (0, 0);
    (u64, i64): (a, b) => Told::Clocks(a, b), Told::Clocks(a, b) => (a, b), (0, 0);
    Vec<u8>: b => Told::Bytes(b), Told::Bytes(b) => b, vec![];
    Vec<String>: n => Told::Names(n), Told::Names(n) => n, vec![];
    Stat: s => Told::Stat(s), Told::Stat(s) => s, Stat::default();
    (Number, Address): (n, a) => Told::Bound(n, a), Told::Bound(n, a) => (n, a), (0, Address::default());
    Child: c => Told::Child(c), Told::Child(c) => c, Child { number: 0, process: 0, pipes: [None; 3] };
}

impl<T: Tells> Tells for Result<T, Error> {
    fn tells(&self) -> Told {
        self.as_ref().map_or_else(|e| Told::Error(Failed(e)), T::tells)
    }

    fn told(t: Told) -> Option<Self> {
        if let Told::Error(e) = t {
            Some(Err(e.0))
        } else {
            T::told(t).map(Ok)
        }
    }

    fn none() -> Self {
        Err("EIO")
    }
}

/// All that was said, in its order. Copies have it in common.
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Log(#[serde(with = "shared")] Arc<Mutex<Vec<Entry>>>);

impl Log {
    fn all(&self) -> std::sync::MutexGuard<'_, Vec<Entry>> {
        self.0.lock().expect("nobody panics with it")
    }
}

mod shared {
    use super::*;
    use serde::{Deserializer, Serializer};

    pub fn serialize<S: Serializer>(all: &Arc<Mutex<Vec<Entry>>>, s: S) -> Result<S::Ok, S::Error> {
        all.lock().expect("nobody panics with it").serialize(s)
    }

    pub fn deserialize<'d, D: Deserializer<'d>>(d: D) -> Result<Arc<Mutex<Vec<Entry>>>, D::Error> {
        Vec::deserialize(d).map(|all| Arc::new(Mutex::new(all)))
    }
}

/// The system that a machine asks. With one that is there it asks that, and writes down what it says if there is a log. Without one
/// it says what the log says.
#[derive(Default)]
pub(super) struct Tape {
    live: Option<Box<dyn Posix>>,
    log: Option<Log>,
    at: usize,
    /// What is done again now ends at this place.
    until: Option<usize>,
    /// What went otherwise than it was written down.
    wrong: Option<&'static str>,
}

const ENDS: &str = "the recording ends before this, and nothing outside is there any more";
const OTHERWISE: &str = "the program asks for something else here than when it was recorded";

/// Of a question: which, and what about.
fn sum(question: impl Hash) -> u32 {
    let mut h = Sum(1);
    question.hash(&mut h);
    h.finish() as u32
}

/// The same with every version of Rust and on all computers, as a recording may be read by another: `std`'s own may change, and a count
/// has the width of a pointer.
struct Sum(u64);

impl Hasher for Sum {
    fn finish(&self) -> u64 {
        self.0
    }

    fn write(&mut self, bytes: &[u8]) {
        for b in bytes.chunks(8) {
            let mut word = [0; 8];
            word[..b.len()].copy_from_slice(b);
            self.write_u64(u64::from_le_bytes(word));
        }
    }

    fn write_u32(&mut self, n: u32) {
        self.write_u64(n as u64);
    }

    fn write_u64(&mut self, n: u64) {
        self.0 = mixed(self.0, n);
    }

    fn write_usize(&mut self, n: usize) {
        self.write_u64(n as u64);
    }

    fn write_isize(&mut self, n: isize) {
        self.write_u64(n as u64);
    }
}

impl Tape {
    pub(super) fn of(live: Box<dyn Posix>) -> Tape {
        Tape { live: Some(live), ..Tape::default() }
    }

    /// From now on what is said is written down.
    pub(super) fn records(&mut self) {
        if self.live.is_some() {
            (self.log, self.at) = (Some(Log::default()), 0);
        }
    }

    pub(super) fn is_live(&self) -> bool {
        self.live.is_some()
    }

    pub(super) fn log(&self) -> Option<&Log> {
        self.log.as_ref()
    }

    /// Of a copy that was read from a file, without its log.
    pub(super) fn has(&mut self, log: &Log) {
        self.log = Some(log.clone());
    }

    pub(super) fn place(&self) -> usize {
        self.at
    }

    /// One that says again what comes from here on. None: nothing is written down.
    pub(super) fn again(&self) -> Option<Tape> {
        Some(Tape { live: None, log: Some(self.log.clone()?), at: self.at, ..Tape::default() })
    }

    pub(super) fn at(at: usize) -> Tape {
        Tape { at, ..Tape::default() }
    }

    pub(super) fn tells_until(&mut self, place: Option<usize>) {
        self.until = place;
    }

    /// Not all is told yet that was told until there.
    pub(super) fn is_before_that(&self) -> bool {
        self.live.is_none() && self.until.is_some_and(|until| self.at < until)
    }

    pub(super) fn wrong(&mut self) -> Option<&'static str> {
        self.wrong.take()
    }

    /// What has come by now, after so many steps. None: nothing more was written down. What was is told one at a time, as it was
    /// written: so whoever does the same again hears of it at the same place, also between two things that take no step.
    pub(super) fn came(&mut self, step: u64, arrives: bool) -> Option<Came> {
        if let Some(live) = &mut self.live {
            let events = std::iter::from_fn(|| live.comes()).collect();
            let c = Came { step, arrives, clocks: live.clocks(), events };
            self.keeps(|| Entry::Came(c.clone()));
            return Some(c);
        }
        if self.until.is_some_and(|until| self.at >= until) {
            return None;
        }
        let log = self.log.as_ref()?.all();
        let Some(Entry::Came(c)) = log.get(self.at).filter(|e| matches!(e, Entry::Came(c) if c.step <= step)) else {
            return None;
        };
        self.at += 1;
        Some(c.clone())
    }

    fn keeps(&mut self, entry: impl FnOnce() -> Entry) {
        if let Some(log) = &self.log {
            log.all().push(entry());
            self.at += 1;
        }
    }

    fn asks<T: Tells>(&mut self, question: impl Hash, live: impl FnOnce(&mut dyn Posix) -> T) -> T {
        if let Some(os) = &mut self.live {
            if self.log.is_none() {
                return live(&mut **os);
            }
            let (sum, answer) = (sum(question), live(&mut **os));
            self.keeps(|| Entry::Told(sum, answer.tells()));
            return answer;
        }
        let entry = self.log.as_ref().and_then(|log| log.all().get(self.at).cloned());
        let told = match entry {
            None => Err(ENDS),
            Some(Entry::Told(s, t)) if s == sum(question) => T::told(t).ok_or(OTHERWISE),
            Some(_) => Err(OTHERWISE),
        };
        self.at += told.is_ok() as usize;
        told.unwrap_or_else(|why| {
            self.wrong.get_or_insert(why);
            T::none()
        })
    }
}

macro_rules! asks {
    ($($name:ident($($arg:ident: $of:ty),*) $(-> $what:ty)?;)*) => {$(
        fn $name(&mut self, $($arg: $of),*) $(-> $what)? {
            self.asks((stringify!($name), $(&$arg),*), |os| os.$name($($arg),*))
        }
    )*};
}

impl Posix for Tape {
    asks! {
        clocks() -> (u64, i64);
        random(count: usize) -> Result<Vec<u8>, Error>;
        open(path: &[u8], flags: u32, mode: u32) -> Result<Number, Error>;
        close(n: Number);
        read(file: Number, most: usize, at: Option<u64>) -> Result<Vec<u8>, Error>;
        write(file: Number, bytes: &[u8], at: Option<u64>) -> Result<usize, Error>;
        seek(file: Number, to: i64, from: u32) -> Result<u64, Error>;
        resize(file: Number, size: u64) -> Result<(), Error>;
        sync(file: Number, contents_only: bool) -> Result<(), Error>;
        locks(file: Number, from: u64, count: u64, shared: Option<bool>) -> Result<bool, Error>;
        waits_to_lock(file: Number, from: u64, count: u64, shared: bool) -> Number;
        stat(of: FileTarget) -> Result<Stat, Error>;
        set_mode(of: FileTarget, mode: u32) -> Result<(), Error>;
        set_owner(of: FileTarget, user: Option<u32>, group: Option<u32>) -> Result<(), Error>;
        set_time(of: FileTarget, at: i64) -> Result<(), Error>;
        list(path: &[u8]) -> Result<Vec<String>, Error>;
        does(path: &[u8], what: &DirOp) -> Result<(), Error>;
        watches(path: &[u8]) -> Result<Number, Error>;
        link_to(path: &[u8]) -> Result<Vec<u8>, Error>;
        real(path: &[u8]) -> Result<Vec<u8>, Error>;
        may(path: &[u8], what: u32) -> Result<(), Error>;
        space(path: &[u8]) -> Result<(u64, u64), Error>;
        prints(errors: bool, bytes: &[u8]) -> Result<(), Error>;
        listens_to_input() -> Number;
        goes_on(n: Number);
        ends(n: Number);
        binds(at: Address) -> Result<(Number, Address), Error>;
        listens(n: Number);
        connects(to: Address) -> Number;
        has_datagrams(at: Address) -> Result<(Number, Address), Error>;
        sends_datagram(n: Number, to: Address, bytes: &[u8], goes: Goes) -> Result<(), Error>;
        joins(n: Number, group: u32, by: u32, joins: bool) -> Result<(), Error>;
        looks_up(name: &str) -> Number;
        names(ip: u32) -> Number;
        starts(command: &Command) -> Result<Child, Error>;
        signals(process: i64, signal: i32) -> Result<(), Error>;
    }

    /// Once, when a machine first has it: before anything can be written down.
    fn about(&mut self) -> About {
        self.live.as_mut().map(|os| os.about()).unwrap_or_default()
    }

    fn sends(&mut self, n: Number, bytes: Vec<u8>) {
        self.asks(("sends", n, bytes.clone()), |os| os.sends(n, bytes))
    }

    fn comes(&mut self) -> Option<Event> {
        self.live.as_mut()?.comes()
    }

    /// Where it is only told again nobody has to wait.
    fn waits(&mut self, most: Duration) {
        if let Some(os) = &mut self.live {
            os.waits(most);
        }
    }
}

/// Bytes as text, four letters for three.
pub(super) mod bytes {
    use serde::{de::Error, Deserialize, Deserializer, Serializer};

    const LETTERS: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

    pub fn serialize<S: Serializer>(all: &[u8], s: S) -> Result<S::Ok, S::Error> {
        let mut text = String::with_capacity(all.len().div_ceil(3) * 4);
        for three in all.chunks(3) {
            let n = (0..3).fold(0, |n, i| n << 8 | *three.get(i).unwrap_or(&0) as usize);
            // One letter more than there are bytes.
            text.extend((0..=three.len()).map(|i| LETTERS[n >> (18 - 6 * i) & 63] as char));
        }
        s.serialize_str(&text)
    }

    pub fn deserialize<'d, D: Deserializer<'d>>(d: D) -> Result<Vec<u8>, D::Error> {
        let text = String::deserialize(d)?;
        let mut numbers = [None; 256];
        LETTERS.iter().enumerate().for_each(|(i, l)| numbers[*l as usize] = Some(i));
        let mut all = Vec::with_capacity(text.len() / 4 * 3 + 2);
        for four in text.as_bytes().chunks(4) {
            let mut n = 0;
            for i in 0..4 {
                let l = four.get(i).map_or(Some(0), |l| numbers[*l as usize]);
                n = n << 6 | l.ok_or_else(|| D::Error::custom("these aren't bytes"))?;
            }
            all.extend((0..four.len() - 1).map(|i| (n >> (16 - 8 * i)) as u8));
        }
        Ok(all)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bytes_are_the_same_after_they_were_written() {
        for n in 0..9 {
            let all: Vec<u8> = (0..n).map(|i| 255 - i * 28).collect();
            let text = serde_json::to_string(&Told::Bytes(all.clone())).unwrap();
            assert!(matches!(serde_json::from_str(&text).unwrap(), Told::Bytes(b) if b == all), "{text}");
        }
    }

    /// Another computer may read the recording: a count is as wide as a pointer, and `std`'s own sums change with its version.
    #[test]
    fn the_sum_of_a_question_is_the_same_everywhere() {
        assert_eq!(sum(("random", 3usize)), sum(("random", 3u64)));
        assert_eq!(sum(("open", b"/a/b".as_slice(), 2u32)), 489_055_720);
    }
}
