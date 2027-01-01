//! The mapping, with a made-up system on its other side: scripted processes ask, and what reaches the system is looked at.

use super::has;
use super::posix::*;
use crate::disk::Error;
use crate::drive::history::History;
use crate::drive::java_machine;
use crate::drive::{Ended, Run};
use crate::guest::scripted::{Call, CallResult};
use crate::guest::Answer;
use crate::memory::Memory;
use crate::net::sockets::Address;
use crate::os::{flags, Machine};
use crate::world::{Step, World};
use determino_base::ip::Ip;
use std::collections::{BTreeMap, VecDeque};
use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

#[derive(Default)]
struct State {
    /// Nanoseconds since 1970, as since it was switched on.
    time: u64,
    /// What happens, and when.
    events: VecDeque<(u64, Event)>,
    /// What each look at the clock takes, and how much longer than asked a wait does: as on a computer that has much to do.
    late: u64,
    next: Number,
    files: BTreeMap<String, Vec<u8>>,
    /// By number: the path, and where it stands.
    open: BTreeMap<Number, (String, usize)>,
    /// Another program has all files locked.
    is_locked: bool,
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
        let mut s = self.has();
        s.time += s.late;
        (s.time, s.time as i64)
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

    fn locks(&mut self, n: Number, from: u64, count: u64, shared: Option<bool>) -> Result<bool, Error> {
        let has_it = !self.has().is_locked;
        Ok(self.asks(format!("lock {n} {from} {count} {shared:?}"), has_it))
    }

    fn waits_to_lock(&mut self, n: Number, from: u64, count: u64, shared: bool) -> Number {
        self.asks(format!("wait to lock {n} {from} {count} {shared}"), ());
        self.has().number()
    }

    fn stat(&mut self, of: FileTarget) -> Result<Stat, Error> {
        let s = self.has();
        let path = match of {
            FileTarget::Path(p) | FileTarget::Itself(p) => text(p),
            FileTarget::Open(n) => s.open[&n].0.clone(),
        };
        let at = s.files.keys().position(|p| *p == path).ok_or("ENOENT")? as u64;
        Ok(Stat { mode: 0o100644, file: (1, at), names: 1, size: s.files[&path].len() as u64, ..Stat::default() })
    }

    fn set_mode(&mut self, _: FileTarget, mode: u32) -> Result<(), Error> {
        self.asks(format!("mode {mode:o}"), Ok(()))
    }

    fn set_owner(&mut self, _: FileTarget, user: Option<u32>, group: Option<u32>) -> Result<(), Error> {
        self.asks(format!("owner {user:?} {group:?}"), Ok(()))
    }

    fn set_time(&mut self, _: FileTarget, at: i64) -> Result<(), Error> {
        self.asks(format!("time {at}"), Ok(()))
    }

    fn list(&mut self, path: &[u8]) -> Result<Vec<String>, Error> {
        let below = text(path) + "/";
        Ok(self.has().files.keys().filter_map(|p| p.strip_prefix(&below).map(String::from)).collect())
    }

    fn does(&mut self, path: &[u8], what: &DirOp) -> Result<(), Error> {
        self.asks(format!("{what:?} {}", text(path)), Ok(()))
    }

    fn watches(&mut self, path: &[u8]) -> Result<Number, Error> {
        let n = self.has().number();
        self.asks(format!("watch {}", text(path)), Ok(n))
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

    fn sends_datagram(&mut self, _: Number, _: Address, _: &[u8], _: Goes) -> Result<(), Error> {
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

    fn comes(&mut self) -> Option<Event> {
        let mut s = self.has();
        let is_due = s.events.front().is_some_and(|e| e.0 <= s.time);
        is_due.then(|| s.events.pop_front().unwrap().1)
    }

    fn waits(&mut self, most: Duration) {
        let mut s = self.has();
        let until = s.time.saturating_add(most.as_nanos() as u64);
        let next = s.events.front().map_or(until, |e| e.0).min(until);
        s.time = s.time.max(next) + s.late;
    }
}

const ME: u32 = 10 << 24 | 9;
const FAR: Address = Address { ip: Ip::Four(20 << 24 | 1), port: 80 };

/// A machine with one scripted process.
fn begins() -> (World, Fake) {
    let (mut world, fake) = (World::default(), Fake::default());
    let mut m = Machine::new("m");
    m.add_scripted("p", vec![]);
    world.add(m);
    world.connect_to(0, Box::new(fake.clone())).unwrap();
    (world, fake)
}

fn does(w: &mut World, call: Call) -> Option<CallResult> {
    w.machines[0].set_scripted_call(0, call).unwrap();
    goes(w)
}

/// What came of the call that it is in. None: it still waits.
fn goes(w: &mut World) -> Option<CallResult> {
    // It rests or goes on for ever, as something could always come: a second of its own time is enough here.
    w.run(&Run { time: 1_000_000_000, ..Run::default() }).unwrap();
    w.machines[0].scripted(0).unwrap().result()
}

fn call(name: &str, words: &[&str]) -> Call {
    Call::parse(name, words).unwrap()
}

#[test]
fn files_are_those_outside() {
    let (mut w, fake) = begins();
    fake.has().files.insert("/there/old".into(), b"there".into());
    assert_eq!(does(&mut w, call("open", &["old", "r"])), Some(CallResult::Open(3)));
    assert_eq!(does(&mut w, call("read", &["3", "100", ""])), Some(CallResult::Bytes(b"there".into())));
    assert_eq!(does(&mut w, call("open", &["/there/new", "w"])), Some(CallResult::Open(4)));
    assert_eq!(does(&mut w, call("write", &["4", "abc", ""])), Some(CallResult::Number(3)));
    assert_eq!(does(&mut w, call("write", &["4", "X", "1"])), Some(CallResult::Number(1)));
    assert_eq!(fake.has().files["/there/new"], b"aXc");
    assert_eq!(does(&mut w, call("list", &["/there"])), Some(CallResult::Names(vec!["new".into(), "old".into()])));
    assert_eq!(does(&mut w, call("open", &["none", "r"])), Some(CallResult::Error("ENOENT".into())));
    does(&mut w, call("close", &["4"]));
    does(&mut w, call("remove", &["new"]));
    assert_eq!(fake.has().open.len(), 1);
    assert_eq!(fake.asked(), ["Remove { directory: false } /there/new"]);
    // Nothing of it is on the machine's own disk.
    assert!(w.machines[0].disk.find("/there/old").is_err());
}

/// A program that holds one keeps others out of its files, and isn't to think that it has what another program has.
#[test]
fn a_lock_on_a_file_is_taken_outside() {
    let (mut w, fake) = begins();
    fake.has().files.insert("/there/old".into(), vec![]);
    does(&mut w, call("open", &["old", "r+"]));
    let n = *fake.has().open.keys().next().unwrap();
    let lock = |waits| call("lock", &["3", "5", "2", "false", waits]);
    assert_eq!(does(&mut w, lock("false")), Some(CallResult::Truth(true)));
    does(&mut w, call("unlock", &["3", "5", "2"]));
    assert_eq!(fake.asked(), [format!("lock {n} 5 2 Some(false)"), format!("lock {n} 5 2 None")]);
    fake.has().is_locked = true;
    assert_eq!(does(&mut w, lock("false")), Some(CallResult::Truth(false)));
    assert_eq!(does(&mut w, lock("true")), None);
    let waits = fake.has().next;
    fake.tells(Event::Locked(waits, Ok(())));
    assert_eq!(goes(&mut w), Some(CallResult::Truth(true)));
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
    assert_eq!(goes(&mut w), Some(CallResult::Bytes(b"one\n".into())));
    // The next is read outside only when this one was here.
    fake.tells(Event::End(1, None));
    assert_eq!(does(&mut w, call("read", &["0", "100", ""])), Some(CallResult::Bytes(vec![])));
    assert_eq!(fake.asked(), ["go on 1"]);
}

#[test]
fn what_comes_between_two_waits_wakes_who_waits() {
    let (mut w, fake) = begins();
    w.machines[0].set_scripted_call(0, call("read", &["0", "100", ""])).unwrap();
    // It is typed while nobody looks, half a second later: nothing else comes that could wake it.
    fake.has().events.push_back((500_000_000, Event::Bytes(1, b"one\n".into())));
    assert_eq!(goes(&mut w), Some(CallResult::Bytes(b"one\n".into())));
}

#[test]
fn a_connection_goes_out_and_comes_back() {
    let (mut w, fake) = begins();
    does(&mut w, Call::Socket);
    assert_eq!(does(&mut w, Call::Connect { fd: 3, to: FAR }), None);
    assert_eq!(fake.asked(), ["connect 1 20.0.0.1:80"]);
    let here = Address { ip: Ip::Four(ME), port: 40000 };
    fake.tells(Event::Connected(1, Ok((here, FAR))));
    assert_eq!(goes(&mut w), Some(CallResult::Open(3)));
    assert_eq!(does(&mut w, call("write", &["3", "question", ""])), Some(CallResult::Number(8)));
    assert_eq!(does(&mut w, call("read", &["3", "3", ""])), None);
    assert_eq!(fake.asked(), ["send 1 question"]);
    fake.tells(Event::Wrote(1, 8));
    fake.tells(Event::Bytes(1, b"answer".into()));
    assert_eq!(goes(&mut w), Some(CallResult::Bytes(b"ans".into())));
    assert_eq!(does(&mut w, call("says all", &["3"])), Some(CallResult::Nothing));
    fake.tells(Event::End(1, None));
    assert_eq!(does(&mut w, call("read", &["3", "10", ""])), Some(CallResult::Bytes(b"wer".into())));
    assert_eq!(does(&mut w, call("read", &["3", "10", ""])), Some(CallResult::Bytes(vec![])));
    assert_eq!(fake.asked(), ["go on 1", "end 1", "close 1"]);
}

#[test]
fn an_error_of_connecting_is_told_by_its_name() {
    let (mut w, fake) = begins();
    does(&mut w, Call::Socket);
    does(&mut w, Call::Connect { fd: 3, to: FAR });
    fake.tells(Event::Connected(1, Err(Failed("EHOSTUNREACH"))));
    assert_eq!(goes(&mut w), Some(CallResult::Error("EHOSTUNREACH".into())));
}

#[test]
fn who_comes_from_outside_is_let_in() {
    let (mut w, fake) = begins();
    does(&mut w, Call::Socket);
    assert_eq!(does(&mut w, call("bind", &["3", "0"])), Some(CallResult::Nothing));
    does(&mut w, call("listen", &["3"]));
    assert_eq!(fake.asked(), ["bind 1 0.0.0.0:0", "listen 1"]);
    assert_eq!(does(&mut w, call("accept", &["3"])), None);
    fake.tells(Event::Accepted(1, 2, Address { ip: Ip::Four(ME), port: 5555 }, FAR));
    fake.tells(Event::Bytes(2, b"hello".into()));
    assert_eq!(goes(&mut w), Some(CallResult::Open(4)));
    assert_eq!(does(&mut w, call("read", &["4", "10", ""])), Some(CallResult::Bytes(b"hello".into())));
    does(&mut w, call("close", &["3"]));
    does(&mut w, call("write", &["4", "bye", ""]));
    assert_eq!(fake.asked(), ["go on 2", "close 1", "send 2 bye"]);
}

#[test]
fn a_copy_has_nothing_outside() {
    let (mut w, _) = begins();
    let mut copy = w.clone();
    assert_eq!(copy, w);
    assert_eq!(does(&mut w, call("write", &["1", "said", ""])), Some(CallResult::Number(4)));
    copy.machines[0].set_scripted_call(0, call("write", &["1", "said", ""])).unwrap();
    assert!(copy.run(&Run::default()).unwrap_err().0.contains("copy"));
}

#[test]
fn a_run_ends_when_somebody_asks_for_it() {
    let (mut w, _) = begins();
    w.machines[0].set_scripted_call(0, call("read", &["0", "1", ""])).unwrap();
    w.set_stop_check(Some(Box::new(|| true)));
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

fn begins_with_a_history() -> (History, Fake) {
    let (w, fake) = begins();
    (History::new(w), fake)
}

/// As [`does`], with each step written down.
fn records(h: &mut History, call: Call) {
    h.machines[0].set_scripted_call(0, call).unwrap();
    h.run(&Run { time: 1_000_000_000, ..Run::default() }).unwrap();
}

fn had(h: &History) -> Option<CallResult> {
    h.machines[0].scripted(0).unwrap().result()
}

#[test]
fn a_copy_of_what_was_recorded_goes_back_and_on_without_the_system() {
    let (mut h, fake) = begins_with_a_history();
    fake.has().files.insert("/there/a".into(), b"one".into());
    records(&mut h, call("open", &["a", "r"]));
    records(&mut h, call("read", &["3", "2", ""]));
    records(&mut h, call("read", &["0", "9", ""]));
    fake.has().events.push_back((9_000_000_000, Event::Bytes(2, b"typed\n".into())));
    h.run(&Run { time: 10_000_000_000, ..Run::default() }).unwrap();
    assert_eq!(had(&h), Some(CallResult::Bytes(b"typed\n".into())));
    // It is really gone, and nobody is asked for it.
    fake.has().files.clear();
    fake.asked();
    let mut c = h.clone();
    assert!(h.is_live() && c.is_recorded() && *h == *c);
    let end = c.world().clone();
    c.undo().unwrap();
    assert_eq!(had(&c), None);
    // The run that only waited, and the call.
    c.undo().unwrap();
    c.undo().unwrap();
    assert_eq!(had(&c), Some(CallResult::Bytes(b"on".into())));
    let clock = c.machines[0].now();
    while c.redo().unwrap() {}
    assert!(*c.world() == end && c.machines[0].now() > clock + 8_000_000_000);
    assert_eq!(had(&c), Some(CallResult::Bytes(b"typed\n".into())));
    assert_eq!(fake.asked(), [""; 0]);
    assert!(h.undo().unwrap_err().0.contains("only a copy of this world"));
    // After its end there is nothing outside.
    c.machines[0].set_scripted_call(0, call("open", &["a", "r"])).unwrap();
    assert!(c.run(&Run::default()).unwrap_err().0.contains("the recording ends"));
}

#[test]
fn a_recording_is_the_same_from_a_file() {
    let (mut h, fake) = begins_with_a_history();
    fake.has().files.insert("/there/a".into(), (0..=255).collect());
    records(&mut h, call("open", &["a", "r"]));
    records(&mut h, call("read", &["3", "300", ""]));
    records(&mut h, call("open", &["none", "r"]));
    let file = std::env::temp_dir().join(format!("determino-recorded-{}", std::process::id()));
    h.save(&file).unwrap();
    let mut read = History::load(&file).unwrap();
    std::fs::remove_file(&file).unwrap();
    assert!(read.is_recorded() && *read == *h);
    assert_eq!(had(&read), Some(CallResult::Error("ENOENT".into())));
    read.undo().unwrap();
    read.undo().unwrap();
    assert_eq!(had(&read), Some(CallResult::Bytes((0..=255).collect())));
}

#[test]
fn in_a_recording_one_goes_along_what_was_done() {
    let (mut h, fake) = begins_with_a_history();
    records(&mut h, call("write", &["1", "a", ""]));
    records(&mut h, call("write", &["1", "b", ""]));
    let (mut c, steps) = (h.clone(), h.steps());
    c.back_by(steps).unwrap();
    assert_eq!(c.run(&Run { most: 1, ..Run::default() }).unwrap(), (Ended::Long, 1));
    assert_eq!(c.steps(), 1);
    assert!(c.step(Step::Drain(0, 0, 0)).unwrap_err().0.contains("within a recorded run"));
    assert_eq!(c.run(&Run::default()).unwrap(), (Ended::Rests, steps - 1));
    assert_eq!(c.machines[0].console, b"ab");
    assert_eq!(fake.asked(), ["output a", "output b"]);
}

#[test]
fn a_recording_changed_in_the_middle_of_a_run_goes_back_and_on() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let (mut w, fake) = (World::default(), Fake::default());
    let mut m = java_machine("m", Memory::plain(), &classes, "SleepsOnce").unwrap();
    m.set_arguments(&["450".into()]);
    w.add(m);
    w.run(&Run { time: 0, ..Run::default() }).unwrap();
    w.connect_to(0, Box::new(fake.clone())).unwrap();
    let mut h = History::new(w);
    h.run(&Run::default()).unwrap();
    let mut c = h.clone();
    c.back_by(20).unwrap();
    let (steps, clock) = (c.steps(), c.machines[0].now());
    c.machines[0].counter.pace += 1;
    while c.undo().unwrap() {}
    assert!(c.steps() == 0 && steps > 0);
    c.on_by(steps).unwrap();
    assert_eq!((c.steps(), c.machines[0].now()), (steps, clock));
}

/// Nobody is asked in a copy whether the run is to end, so it ends where the recording says.
#[test]
fn a_recording_of_an_interrupted_run_goes_back_and_on() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let (mut w, fake) = (World::default(), Fake::default());
    let mut m = java_machine("m", Memory::plain(), &classes, "SleepsOnce").unwrap();
    m.set_arguments(&["450".into()]);
    w.add(m);
    w.run(&Run { time: 0, ..Run::default() }).unwrap();
    w.connect_to(0, Box::new(fake.clone())).unwrap();
    let mut h = History::new(w);
    let mut interrupted = 0;
    // With one look that says no, it is interrupted as it waits.
    for after in [1, 1, 2] {
        let mut asked = 0;
        h.set_stop_check(Some(Box::new(move || {
            asked += 1;
            asked > after
        })));
        interrupted += (h.run(&Run::default()).unwrap().0 == Ended::Interrupted) as u32;
    }
    h.set_stop_check(None);
    h.run(&Run::default()).unwrap();
    assert!(interrupted > 1 && fake.asked().iter().any(|a| a.contains("awake")));
    let mut c = h.clone();
    while c.undo().unwrap() {}
    while c.redo().unwrap() {}
    assert!(c.steps() == h.steps() && *c.world() == *h.world());
}

/// The clock goes past the time that a thread sleeps until while nobody looks: in a wait that takes longer than it should, or
/// between two looks. The run would rest then, and the program sleep for ever.
#[test]
fn who_sleeps_goes_on_though_its_time_was_over_before_anybody_looked() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    for late in [0, 1, 70_000_000, 130_000_000, 10_000_000_000] {
        let (mut w, fake) = (World::default(), Fake::default());
        let mut m = java_machine("m", Memory::plain(), &classes, "SleepsOnce").unwrap();
        m.set_arguments(&["450".into()]);
        w.add(m);
        // Its class is on the machine's own disk: it is connected once it sleeps.
        w.run(&Run { time: 0, ..Run::default() }).unwrap();
        w.connect_to(0, Box::new(fake.clone())).unwrap();
        fake.has().late = late;
        w.run(&Run::default()).unwrap();
        let asked = fake.asked();
        assert!(asked.iter().any(|a| a.contains("awake")), "{late}: {asked:?}");
    }
}

/// Each list of a computer's interfaces asks for its own name, and a Mac may take half a minute for that.
#[test]
fn a_computer_is_asked_for_its_own_name_once() {
    let (mut w, fake) = begins();
    let asks = |w: &World, name| has(w.outside.real.as_ref().unwrap()).looks_up(name, name == "fake");
    let n = asks(&w, "fake").unwrap();
    fake.tells(Event::Known(n, vec![ME]));
    goes(&mut w);
    assert_eq!(asks(&w, "fake"), Err(Answer::Addresses(vec![Ip::Four(ME)])));
    let n = asks(&w, "other").unwrap();
    fake.tells(Event::Known(n, vec![7]));
    goes(&mut w);
    assert!(asks(&w, "other").is_ok());
    assert_eq!(fake.asked().iter().filter(|a| a.ends_with(" fake")).count(), 1);
}
