//! The mapping, with a made-up system on its other side: processes that are played ask, and what reaches the system is looked at.

use super::posix::*;
use crate::disk::Error;
use crate::guest::Answer;
use crate::net::ip::Ip;
use crate::net::sockets::Address;
use crate::os::{flags, Machine};
use crate::played::{Call, Told};
use crate::script::{Ended, Run};
use crate::world::World;
use std::collections::{BTreeMap, VecDeque};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

#[derive(Default)]
struct State {
    /// Nanoseconds since 1970, as since it was switched on.
    time: u64,
    /// What happens, and when.
    events: VecDeque<(u64, Event)>,
    next: Number,
    files: BTreeMap<String, Vec<u8>>,
    /// By number: the path, and where it stands.
    open: BTreeMap<Number, (String, usize)>,
    /// What happens is seen only by who doesn't wait.
    comes_between: bool,
    /// What was asked of it, but for files and time.
    asked: Vec<String>,
}

impl State {
    fn number(&mut self) -> Number {
        self.next += 1;
        self.next
    }

    fn file(&mut self, n: Number) -> Result<&mut Vec<u8>, Error> {
        let path = &self.open.get(&n).ok_or("EBADF")?.0;
        self.files.get_mut(path).ok_or("EIO")
    }
}

/// A system that has some files in one directory, a clock that goes on while somebody waits, and the events that a test gives it.
#[derive(Clone, Default)]
struct Fake(Arc<Mutex<State>>);

impl Fake {
    fn has(&self) -> MutexGuard<'_, State> {
        self.0.lock().unwrap()
    }

    fn tells(&self, e: Event) {
        self.has().events.push_back((0, e));
    }

    /// What was asked since the last time.
    fn asked(&self) -> Vec<String> {
        std::mem::take(&mut self.has().asked)
    }

    fn asks<T>(&self, what: impl Into<String>, answer: T) -> T {
        self.has().asked.push(what.into());
        answer
    }
}

fn text(b: &[u8]) -> String {
    String::from_utf8_lossy(b).into_owned()
}

fn shown(a: Address) -> String {
    match a.ip {
        Ip::Four(ip) => format!("{}:{}", std::net::Ipv4Addr::from(ip), a.port),
        ip => format!("{ip:?}:{}", a.port),
    }
}

impl Posix for Fake {
    fn about(&mut self) -> About {
        About { host: "fake".into(), ip: Some(ME), process: 4321, directory: "/there".into(), ..About::default() }
    }

    fn clocks(&mut self) -> (u64, i64) {
        let time = self.has().time;
        (time, time as i64)
    }

    fn random(&mut self, count: usize) -> Result<Vec<u8>, Error> {
        Ok(vec![7; count])
    }

    fn open(&mut self, path: &[u8], how: u32, _: u32) -> Result<Number, Error> {
        let (path, mut s) = (text(path), self.has());
        match s.files.contains_key(&path) {
            false if how & flags::MAKE == 0 => return Err("ENOENT"),
            is_there if !is_there || how & flags::CUT != 0 => _ = s.files.insert(path.clone(), vec![]),
            _ => {}
        }
        let n = s.number();
        s.open.insert(n, (path, 0));
        Ok(n)
    }

    fn close(&mut self, n: Number) {
        let was = self.has().open.remove(&n);
        if was.is_none() {
            self.asks(format!("close {n}"), ());
        }
    }

    fn read(&mut self, n: Number, most: usize, at: Option<u64>) -> Result<Vec<u8>, Error> {
        let mut s = self.has();
        let from = at.map_or(s.open[&n].1, |at| at as usize);
        let bytes: Vec<u8> = s.file(n)?.iter().skip(from).take(most).copied().collect();
        if at.is_none() {
            s.open.get_mut(&n).unwrap().1 += bytes.len();
        }
        Ok(bytes)
    }

    fn write(&mut self, n: Number, bytes: &[u8], at: Option<u64>) -> Result<usize, Error> {
        let mut s = self.has();
        let from = at.map_or(s.open[&n].1, |at| at as usize);
        let file = s.file(n)?;
        file.resize(file.len().max(from + bytes.len()), 0);
        file[from..from + bytes.len()].copy_from_slice(bytes);
        if at.is_none() {
            s.open.get_mut(&n).unwrap().1 += bytes.len();
        }
        Ok(bytes.len())
    }

    fn seek(&mut self, n: Number, to: i64, from: u32) -> Result<u64, Error> {
        let mut s = self.has();
        let base = [0, s.open[&n].1, s.file(n)?.len()][from as usize] as i64;
        s.open.get_mut(&n).unwrap().1 = (base + to) as usize;
        Ok((base + to) as u64)
    }

    fn resize(&mut self, n: Number, size: u64) -> Result<(), Error> {
        self.has().file(n)?.resize(size as usize, 0);
        Ok(())
    }

    fn sync(&mut self, _: Number, _: bool) -> Result<(), Error> {
        self.asks("sync", Ok(()))
    }

    fn stat(&mut self, of: Which) -> Result<Stat, Error> {
        let s = self.has();
        let path = match of {
            Which::Path(p) | Which::Itself(p) => text(p),
            Which::Open(n) => s.open[&n].0.clone(),
        };
        let at = s.files.keys().position(|p| *p == path).ok_or("ENOENT")? as u64;
        Ok(Stat { mode: 0o100644, file: (1, at), names: 1, size: s.files[&path].len() as u64, changed: 0 })
    }

    fn set_mode(&mut self, _: Which, mode: u32) -> Result<(), Error> {
        self.asks(format!("mode {mode:o}"), Ok(()))
    }

    fn set_time(&mut self, _: Which, at: i64) -> Result<(), Error> {
        self.asks(format!("time {at}"), Ok(()))
    }

    fn list(&mut self, path: &[u8]) -> Result<Vec<String>, Error> {
        let below = text(path) + "/";
        Ok(self.has().files.keys().filter_map(|p| p.strip_prefix(&below).map(String::from)).collect())
    }

    fn does(&mut self, path: &[u8], what: &Does) -> Result<(), Error> {
        self.asks(format!("{what:?} {}", text(path)), Ok(()))
    }

    fn link_to(&mut self, _: &[u8]) -> Result<Vec<u8>, Error> {
        Err("EINVAL")
    }

    fn real(&mut self, path: &[u8]) -> Result<Vec<u8>, Error> {
        Ok(path.to_vec())
    }

    fn may(&mut self, _: &[u8], _: u32) -> Result<(), Error> {
        Ok(())
    }

    fn space(&mut self, _: &[u8]) -> Result<(u64, u64), Error> {
        Ok((1 << 20, 1 << 30))
    }

    fn prints(&mut self, errors: bool, bytes: &[u8]) -> Result<(), Error> {
        self.asks(format!("{} {}", if errors { "errors" } else { "output" }, text(bytes)), Ok(()))
    }

    fn listens_to_input(&mut self) -> Number {
        let n = self.has().number();
        self.asks(format!("input {n}"), n)
    }

    fn goes_on(&mut self, n: Number) {
        self.asks(format!("go on {n}"), ());
    }

    fn sends(&mut self, n: Number, bytes: Vec<u8>) {
        self.asks(format!("send {n} {}", text(&bytes)), ());
    }

    fn ends(&mut self, n: Number) {
        self.asks(format!("end {n}"), ());
    }

    fn binds(&mut self, at: Address) -> Result<(Number, Address), Error> {
        let n = self.has().number();
        self.asks(format!("bind {n} {}", shown(at)), Ok((n, Address { port: 5555, ..at })))
    }

    fn listens(&mut self, n: Number) {
        self.asks(format!("listen {n}"), ());
    }

    fn connects(&mut self, to: Address) -> Number {
        let n = self.has().number();
        self.asks(format!("connect {n} {}", shown(to)), n)
    }

    fn has_datagrams(&mut self, _: Address) -> Result<(Number, Address), Error> {
        Err("EACCES")
    }

    fn sends_datagram(&mut self, _: Number, _: Address, _: &[u8], _: bool) -> Result<(), Error> {
        Err("EACCES")
    }

    fn joins(&mut self, _: Number, _: u32, _: u32, _: bool) -> Result<(), Error> {
        Err("EACCES")
    }

    fn looks_up(&mut self, name: &str) -> Number {
        let n = self.has().number();
        self.asks(format!("look up {n} {name}"), n)
    }

    fn names(&mut self, _: u32) -> Number {
        self.has().number()
    }

    fn starts(&mut self, _: &Command) -> Result<Child, Error> {
        Err("EACCES")
    }

    fn signals(&mut self, _: i64, _: i32) -> Result<(), Error> {
        Err("ESRCH")
    }

    fn next(&mut self, wait: Duration) -> Option<Event> {
        let mut s = self.has();
        let until = s.time.saturating_add(wait.as_nanos() as u64);
        let is_due = s.events.front().is_some_and(|e| e.0 <= until && !(s.comes_between && !wait.is_zero()));
        s.time = if is_due { s.time.max(s.events[0].0) } else { until };
        is_due.then(|| s.events.pop_front().unwrap().1)
    }
}

const ME: u32 = 10 << 24 | 9;
const FAR: Address = Address { ip: Ip::Four(20 << 24 | 1), port: 80 };

/// A machine with one process that is played.
fn begins() -> (World, Fake) {
    let (mut world, fake) = (World::default(), Fake::default());
    let mut m = Machine::new("m");
    m.plays("p", vec![]);
    world.add(m);
    world.goes_outside_by(0, Box::new(fake.clone())).unwrap();
    (world, fake)
}

fn does(w: &mut World, call: Call) -> Option<Told> {
    w.machines[0].tells_it(0, call).unwrap();
    goes(w)
}

/// What came of the call that it is in. None: it still waits.
fn goes(w: &mut World) -> Option<Told> {
    // It rests or goes on for ever, as something could always come: a second of its own time is enough here.
    w.run(&Run { time: 1_000_000_000, ..Run::default() }).unwrap();
    w.machines[0].played(0).unwrap().told()
}

fn call(name: &str, words: &[&str]) -> Call {
    Call::of(name, words).unwrap()
}

#[test]
fn files_are_those_outside() {
    let (mut w, fake) = begins();
    fake.has().files.insert("/there/old".into(), b"there".into());
    assert_eq!(does(&mut w, call("open", &["old", "r"])), Some(Told::Open(3)));
    assert_eq!(does(&mut w, call("read", &["3", "100", ""])), Some(Told::Bytes(b"there".into())));
    assert_eq!(does(&mut w, call("open", &["/there/new", "w"])), Some(Told::Open(4)));
    assert_eq!(does(&mut w, call("write", &["4", "abc", ""])), Some(Told::Number(3)));
    assert_eq!(does(&mut w, call("write", &["4", "X", "1"])), Some(Told::Number(1)));
    assert_eq!(fake.has().files["/there/new"], b"aXc");
    assert_eq!(does(&mut w, call("list", &["/there"])), Some(Told::Names(vec!["new".into(), "old".into()])));
    assert_eq!(does(&mut w, call("open", &["none", "r"])), Some(Told::Error("ENOENT".into())));
    does(&mut w, call("close", &["4"]));
    does(&mut w, call("remove", &["new"]));
    assert_eq!(fake.has().open.len(), 1);
    assert_eq!(fake.asked(), ["Remove { directory: false } /there/new"]);
    // Nothing of it is on the machine's own disk.
    assert!(w.machines[0].disk.find("/there/old").is_err());
}

#[test]
fn output_and_errors_go_to_two_places() {
    let (mut w, fake) = begins();
    does(&mut w, call("write", &["1", "said", ""]));
    does(&mut w, call("write", &["2", "wrong", ""]));
    assert_eq!(fake.asked(), ["output said", "errors wrong"]);
    assert_eq!(w.machines[0].console, b"saidwrong");
}

#[test]
fn what_is_typed_comes_line_by_line_until_it_ends() {
    let (mut w, fake) = begins();
    assert_eq!(does(&mut w, call("read", &["0", "100", ""])), None);
    assert_eq!(fake.asked(), ["input 1"]);
    fake.tells(Event::Bytes(1, b"one\n".into()));
    assert_eq!(goes(&mut w), Some(Told::Bytes(b"one\n".into())));
    // The next is read outside only when this one was here.
    fake.tells(Event::End(1, None));
    assert_eq!(does(&mut w, call("read", &["0", "100", ""])), Some(Told::Bytes(vec![])));
    assert_eq!(fake.asked(), ["go on 1"]);
}

#[test]
fn what_comes_between_two_waits_wakes_who_waits() {
    let (mut w, fake) = begins();
    fake.has().comes_between = true;
    w.machines[0].tells_it(0, call("read", &["0", "100", ""])).unwrap();
    // It is typed while nobody looks, half a second later: nothing else comes that could wake it.
    fake.has().events.push_back((500_000_000, Event::Bytes(1, b"one\n".into())));
    assert_eq!(goes(&mut w), Some(Told::Bytes(b"one\n".into())));
}

#[test]
fn a_connection_goes_out_and_comes_back() {
    let (mut w, fake) = begins();
    does(&mut w, Call::Socket);
    assert_eq!(does(&mut w, Call::Connect { fd: 3, to: FAR }), None);
    assert_eq!(fake.asked(), ["connect 1 20.0.0.1:80"]);
    let here = Address { ip: Ip::Four(ME), port: 40000 };
    fake.tells(Event::Connected(1, Ok((here, FAR))));
    assert_eq!(goes(&mut w), Some(Told::Open(3)));
    assert_eq!(does(&mut w, call("write", &["3", "question", ""])), Some(Told::Number(8)));
    assert_eq!(does(&mut w, call("read", &["3", "3", ""])), None);
    assert_eq!(fake.asked(), ["send 1 question"]);
    fake.tells(Event::Wrote(1, 8));
    fake.tells(Event::Bytes(1, b"answer".into()));
    assert_eq!(goes(&mut w), Some(Told::Bytes(b"ans".into())));
    assert_eq!(does(&mut w, call("says all", &["3"])), Some(Told::Nothing));
    fake.tells(Event::End(1, None));
    assert_eq!(does(&mut w, call("read", &["3", "10", ""])), Some(Told::Bytes(b"wer".into())));
    assert_eq!(does(&mut w, call("read", &["3", "10", ""])), Some(Told::Bytes(vec![])));
    assert_eq!(fake.asked(), ["go on 1", "end 1", "close 1"]);
}

#[test]
fn an_error_of_connecting_is_told_by_its_name() {
    let (mut w, fake) = begins();
    does(&mut w, Call::Socket);
    does(&mut w, Call::Connect { fd: 3, to: FAR });
    fake.tells(Event::Connected(1, Err("EHOSTUNREACH")));
    assert_eq!(goes(&mut w), Some(Told::Error("EHOSTUNREACH".into())));
}

#[test]
fn who_comes_from_outside_is_let_in() {
    let (mut w, fake) = begins();
    does(&mut w, Call::Socket);
    assert_eq!(does(&mut w, call("bind", &["3", "0"])), Some(Told::Nothing));
    does(&mut w, call("listen", &["3"]));
    assert_eq!(fake.asked(), ["bind 1 0.0.0.0:0", "listen 1"]);
    assert_eq!(does(&mut w, call("accept", &["3"])), None);
    fake.tells(Event::Accepted(1, 2, Address { ip: Ip::Four(ME), port: 5555 }, FAR));
    fake.tells(Event::Bytes(2, b"hello".into()));
    assert_eq!(goes(&mut w), Some(Told::Open(4)));
    assert_eq!(does(&mut w, call("read", &["4", "10", ""])), Some(Told::Bytes(b"hello".into())));
    does(&mut w, call("close", &["3"]));
    does(&mut w, call("write", &["4", "bye", ""]));
    assert_eq!(fake.asked(), ["go on 2", "close 1", "send 2 bye"]);
}

#[test]
fn a_copy_has_nothing_outside() {
    let (mut w, _) = begins();
    let mut copy = w.clone();
    assert_eq!(copy, w);
    assert_eq!(does(&mut w, call("write", &["1", "said", ""])), Some(Told::Number(4)));
    copy.machines[0].tells_it(0, call("write", &["1", "said", ""])).unwrap();
    assert!(copy.run(&Run::default()).unwrap_err().0.contains("copy"));
}

#[test]
fn a_run_ends_when_somebody_asks_for_it() {
    let (mut w, _) = begins();
    w.machines[0].tells_it(0, call("read", &["0", "1", ""])).unwrap();
    w.asks_to_end(Some(Box::new(|| true)));
    // Nothing is typed, ever: else it would wait on.
    assert_eq!(w.run(&Run::default()).unwrap().0, Ended::Interrupted);
}

#[test]
fn the_process_has_the_number_that_it_has_outside() {
    let (mut w, _) = begins();
    let me = w.asks_outside((0, 0, 0), &crate::guest::Request::Me).unwrap();
    assert_eq!(me, None);
    assert_eq!(w.machines[0].serve(0, 0, crate::guest::Request::Me, 0).unwrap(), Answer::Word(4321));
}
