//! The real system's files, call by call. The JDK's own stay where they are, under `/jdk`.
//!
//! What there is no way to is told: attributes beside a file's contents aren't there.

use super::connection::bytes_of;
use super::posix::{DirOp, FileTarget, Number, Posix, Stat};
use crate::disk::{plain, About, Error, Node, Owner, Place};
use crate::guest::{Answer, AttributeCall, Bytes, IoTarget, PathCall, Request, Stop};
use crate::memory::mapped::PAGE;
use crate::net::sockets::{happens, Watched};
use crate::os::{flags, net_calls, Machine, Thing};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

type Known = Result<Answer, Error>;

const FORMAT: u32 = 0o170000;
const REGULAR: u32 = 0o100000;
const DIRECTORY: u32 = 0o40000;
/// As much as is read in one go.
const MOST: u64 = 1 << 23;

/// A file with more bytes than this can't be mapped.
const LARGEST: u64 = 1 << 32;

/// A file that is mapped has a copy on the machine's own disk, which the machine's memory goes with.
#[derive(Clone, Serialize, Deserialize)]
struct Copy {
    /// Open for as long as it is mapped, and for writing if any mapping is written to it.
    file: Number,
    writes: bool,
    node: Node,
    path: String,
}

#[derive(Clone, Serialize, Deserialize)]
pub(super) struct Files {
    /// Where the JDK is on the host.
    home: Vec<u8>,
    /// The paths by which they were opened.
    open: BTreeMap<Number, Vec<u8>>,
    /// By what [`Stat::file`] says.
    #[serde(with = "crate::memory::pairs")]
    copies: BTreeMap<(u64, u64), Copy>,
    /// Directories that are watched: by which inotify, and its number for them.
    watched: BTreeMap<Number, (u32, i32)>,
}

fn stat(m: Stat) -> Answer {
    Answer::About(About {
        words: vec![m.mode as i64, m.file.1 as i64, m.names as i64, m.size as i64, m.changed],
        owner: Owner { user: m.user, group: m.group },
        device: m.file.0 as i64,
    })
}

fn is_of_the_jdk(path: &[u8]) -> bool {
    path.strip_prefix(b"/jdk").is_some_and(|r| r.is_empty() || r[0] == b'/')
}

/// `path`, seen from there.
pub(super) fn joined(directory: &str, path: &[u8]) -> Vec<u8> {
    match path.first() {
        Some(b'/') => path.to_vec(),
        // No path at all is an error, and not the directory.
        None => vec![],
        _ => [directory.trim_end_matches('/').as_bytes(), b"/", path].concat(),
    }
}

impl Files {
    pub(super) fn new(home: Vec<u8>) -> Files {
        Files { home, open: BTreeMap::new(), copies: BTreeMap::new(), watched: BTreeMap::new() }
    }

    /// What the machine calls the JDK's directory is somewhere else on the host.
    pub(super) fn to_host_path(&self, word: &[u8]) -> Vec<u8> {
        if is_of_the_jdk(word) {
            [&self.home, &word[4..]].concat()
        } else {
            word.to_vec()
        }
    }

    /// The path that a call is about, from the directory that the process is in. None: it is the JDK's.
    fn path(machine: &Machine, who: (u32, u32), b: &Bytes) -> Option<Vec<u8>> {
        let bytes = bytes_of(machine, who, b);
        (!is_of_the_jdk(&bytes)).then(|| joined(&machine.processes[who.0 as usize].directory, &bytes))
    }

    /// None: the call isn't about a file of the host's.
    pub(super) fn answers(
        &mut self,
        machine: &mut Machine,
        os: &mut dyn Posix,
        who: (u32, u32),
        r: &Request,
    ) -> Result<Option<Known>, Stop> {
        self.moves(machine, os);
        let path = match r {
            Request::Open { path, .. }
            | Request::Stat(IoTarget::Path(path) | IoTarget::Itself(path))
            | Request::List(path)
            | Request::Map { of: IoTarget::Path(path) | IoTarget::Itself(path), .. }
            | Request::WatchPath { path, .. }
            | Request::Path { path, .. } => path,
            Request::SyncMapped { .. } => {
                // The machine's own rules say whether it is an error.
                self.copies.values().for_each(|c| _ = os.sync(c.file, true));
                return Ok(None);
            }
            _ => return Ok(self.about_open(machine, os, who, r)),
        };
        let Some(path) = Files::path(machine, who, path) else { return Ok(None) };
        Ok(Some(match r {
            Request::Open { flags, mode, .. } => self.opens(machine, os, who.0, path, *flags, *mode),
            Request::Stat(IoTarget::Path(_)) => os.stat(FileTarget::Path(&path)).map(stat),
            Request::Stat(_) => os.stat(FileTarget::Itself(&path)).map(stat),
            Request::List(_) => os.list(&path).map(|n| Answer::Names(n, Vec::new())),
            Request::Map { from, count, writes, private, .. } => {
                let flags = if *writes && !private { flags::READ_AND_WRITE } else { 0 };
                os.open(&path, flags, 0).and_then(|f| {
                    let done = self.maps(machine, os, who.0, (f, flags != 0), (*from, *count), *private);
                    self.closes(os, f);
                    done
                })
            }
            Request::WatchPath { fd, what, .. } => {
                let open = machine.processes[who.0 as usize].number(*fd).map(|n| &machine.open[&n].thing);
                // The machine's own rules say what is wrong with it.
                let Some(Thing::Changes(changes)) = open else { return Ok(None) };
                self.watches(machine, os, *changes, &path, *what)
            }
            Request::Path { call, .. } => about_path(machine, os, who, &path, call),
            _ => unreachable!("it has a path"),
        }))
    }

    fn watches(&mut self, machine: &mut Machine, os: &mut dyn Posix, changes: u32, path: &[u8], what: u32) -> Known {
        let about = os.stat(FileTarget::Path(path))?;
        if about.mode & FORMAT != DIRECTORY {
            return Err("ENOTDIR");
        }
        if what & happens::ALL == 0 {
            return Err("EINVAL");
        }
        os.may(path, 4)?;
        let watch = machine.changes(changes).watch(Watched::HostFile(about.file.0, about.file.1), what);
        if !self.watched.values().any(|w| *w == (changes, watch)) {
            self.watched.insert(os.watches(path)?, (changes, watch));
        }
        Ok(Answer::Word(watch as i64))
    }

    /// Something happened in a directory that is watched.
    pub(super) fn changed(&mut self, machine: &mut Machine, n: Number, all: Vec<(String, u32)>) {
        let Some((changes, watch)) = self.watched.get(&n) else { return };
        if let Some(c) = machine.sockets.changes.get_mut(changes) {
            all.into_iter().for_each(|(name, what)| c.hears(*watch, what, name));
            machine.notice();
        }
    }

    pub(super) fn can_come(&self) -> bool {
        !self.watched.is_empty()
    }

    fn opens(
        &mut self,
        machine: &mut Machine,
        os: &mut dyn Posix,
        p: u32,
        path: Vec<u8>,
        flags: u32,
        mode: u32,
    ) -> Known {
        machine.may_open(p, 1)?;
        let n = os.open(&path, flags, mode)?;
        self.open.insert(n, path);
        Ok(Answer::Word(machine.leads_to(p, Thing::HostFile(n), flags)? as i64))
    }

    /// The real file that a process has open as this.
    pub(super) fn number(&self, machine: &Machine, p: u32, fd: u32) -> Option<Number> {
        match machine.open[&machine.processes[p as usize].number(fd)?].thing {
            Thing::HostFile(n) if self.open.contains_key(&n) => Some(n),
            _ => None,
        }
    }

    fn about_open(
        &mut self,
        machine: &mut Machine,
        os: &mut dyn Posix,
        (p, t): (u32, u32),
        r: &Request,
    ) -> Option<Known> {
        let fd = match r {
            Request::Stat(IoTarget::Number(fd)) | Request::Map { of: IoTarget::Number(fd), .. } => *fd,
            Request::Read { fd, .. }
            | Request::Scatter { fd, .. }
            | Request::Write { fd, .. }
            | Request::Left { fd, .. }
            | Request::Seek { fd, .. }
            | Request::Resize { fd, .. }
            | Request::Changed { fd, .. }
            | Request::Mode { fd, .. }
            | Request::Owner { fd, .. }
            | Request::Attribute { of: IoTarget::Number(fd), .. }
            | Request::PathOf { fd }
            | Request::LinkOf { fd }
            | Request::Sync { fd, .. }
            | Request::LockPart { fd, .. }
            | Request::UnlockPart { fd, .. } => *fd,
            _ => return None,
        };
        let open = &machine.open[&machine.processes[p as usize].number(fd)?];
        let (Thing::HostFile(n), flags) = (&open.thing, open.flags) else { return None };
        let (n, writes) = (*n, flags & 3 != 0);
        let size = |os: &mut dyn Posix| os.stat(FileTarget::Open(n)).map(|m| m.size);
        let done = |done: Result<(), Error>| done.map(|()| Answer::Done);
        Some(match r {
            Request::Stat(_) => os.stat(FileTarget::Open(n)).map(stat),
            Request::Map { writes: shares, private, .. }
                if flags & 3 == flags::WRITE || *shares && !private && !writes =>
            {
                Err("EACCES")
            }
            Request::Map { from, count, private, .. } => {
                self.maps(machine, os, p, (n, writes), (*from, *count), *private)
            }
            Request::Read { max, at, .. } => read(os, n, *max as u64, *at).map(Answer::Bytes),
            Request::Scatter { from, count, .. } => {
                let places = machine.processes[p as usize].parts(t, *from, *count);
                let most = places.iter().map(|l| l.1).sum();
                read(os, n, most, None).map(|b| net_calls::in_parts(places, b))
            }
            Request::Write { bytes, at, .. } => {
                let bytes = bytes_of(machine, (p, t), bytes);
                // One that has a copy: where in it they come to be.
                let copy = if self.copies.is_empty() { None } else { os.stat(FileTarget::Open(n)).ok() };
                let copy = copy.and_then(|m| Some((self.copies.get(&m.file)?.node, m.size)));
                let from = match at {
                    _ if copy.is_none() => Ok(0),
                    _ if flags & flags::APPEND != 0 => Ok(copy.expect("there is one").1),
                    Some(at) => Ok(*at),
                    None => os.seek(n, 0, 1),
                };
                let done = os.write(n, &bytes, *at);
                if let (Ok(count), Some((node, _)), Ok(from)) = (&done, copy, from) {
                    machine.copies_write(node, from, &bytes[..*count], (p, t));
                }
                done.map(|n| Answer::Word(n as i64))
            }
            Request::Left { .. } => size(os).and_then(|all| {
                let at = os.seek(n, 0, 1)?;
                Ok(Answer::Word(all.saturating_sub(at) as i64))
            }),
            Request::Seek { to, from, .. } => os.seek(n, *to, *from).map(|n| Answer::Word(n as i64)),
            Request::Resize { size, .. } => done(os.resize(n, *size)),
            Request::Changed { at, .. } => done(os.set_time(FileTarget::Open(n), *at)),
            Request::Mode { mode, .. } => done(os.set_mode(FileTarget::Open(n), *mode)),
            Request::Owner { user, group, .. } => done(os.set_owner(FileTarget::Open(n), *user, *group)),
            // None are there, and none can be made.
            Request::Attribute { call: AttributeCall::Names { most: 0 }, .. } => Ok(Answer::Word(0)),
            Request::Attribute { call: AttributeCall::Names { .. }, .. } => Ok(Answer::Bytes(vec![])),
            Request::Attribute { .. } => Err("EOPNOTSUPP"),
            Request::PathOf { .. } => Ok(Answer::Bytes(self.open[&n].clone())),
            Request::Sync { contents_only, .. } => done(os.sync(n, *contents_only)),
            Request::LockPart { from, count, shared, .. } => match os.locks(n, *from, *count, Some(*shared)) {
                Ok(false) => Err("EAGAIN"),
                done => done.map(|_| Answer::Word(1)),
            },
            Request::UnlockPart { from, count, .. } => os.locks(n, *from, *count, None).map(|_| Answer::Done),
            _ => unreachable!("one of those"),
        })
    }

    fn maps(
        &mut self,
        machine: &mut Machine,
        os: &mut dyn Posix,
        p: u32,
        (file, writes): (Number, bool),
        (from, count): (u64, u64),
        private: bool,
    ) -> Known {
        let about = os.stat(FileTarget::Open(file))?;
        if about.mode & FORMAT != REGULAR {
            return Err("ENODEV");
        }
        // Simple: all of the file is read, whatever part is mapped.
        if about.size > LARGEST {
            return Err("ENOMEM");
        }
        let mut bytes = Vec::with_capacity(about.size as usize);
        loop {
            let more = os.read(file, MOST as usize, Some(bytes.len() as u64))?;
            if more.is_empty() {
                break;
            }
            bytes.extend(more);
        }
        let count = if count == u64::MAX { bytes.len() as u64 } else { count };
        if count == 0 || !from.is_multiple_of(PAGE) {
            return Err("EINVAL");
        }
        let of = match self.copies.get(&about.file) {
            _ if private => Place::Node(Node::MAX),
            Some(c) => {
                machine.copies_are(c.node, &bytes);
                let node = c.node;
                if writes && !c.writes {
                    // What is stored has to go by one that can write.
                    let c = self.copies.get_mut(&about.file).expect("the same");
                    let old = std::mem::replace(&mut c.file, file);
                    c.writes = true;
                    if !self.open.contains_key(&old) {
                        os.close(old);
                    }
                }
                Place::Node(node)
            }
            None => {
                let path = format!("/host/{file}");
                machine.disk.put(&path, bytes.clone())?;
                let Place::Node(node) = machine.disk.find(&path)? else { unreachable!("it was put there") };
                machine.goes_through.insert(node);
                self.copies.insert(about.file, Copy { file, writes, node, path });
                Place::Node(node)
            }
        };
        let space = &mut machine.processes[p as usize].memory.space;
        let at = space.map(of, &bytes, None, private, (from, count)).ok_or("ENOMEM")?;
        Ok(Answer::Words(vec![at as i64, count as i64]))
    }

    /// The machine has it open no more. A copy may still need it.
    fn closes(&mut self, os: &mut dyn Posix, n: Number) {
        self.open.remove(&n);
        if !self.copies.values().any(|c| c.file == n) {
            os.close(n);
        }
    }

    /// What was stored in mapped files is written to them, and what nobody has open any more is closed.
    pub(super) fn moves(&mut self, machine: &mut Machine, os: &mut dyn Posix) {
        for (node, from, bytes) in std::mem::take(&mut machine.stored) {
            if let Some(c) = self.copies.values().find(|c| c.node == node) {
                _ = os.write(c.file, &bytes, Some(from));
            }
        }
        for n in std::mem::take(&mut machine.let_go) {
            self.closes(os, n);
        }
        let changes = &machine.sockets.changes;
        self.watched.retain(|n, (c, watch)| {
            let lasts = changes.get(c).is_some_and(|c| c.watches.contains_key(watch));
            if !lasts {
                os.close(*n);
            }
            lasts
        });
        let is_mapped = |n: Node| machine.processes.iter().any(|p| p.memory.space.file(n).is_some());
        let gone: Vec<_> = self.copies.iter().filter(|c| !is_mapped(c.1.node)).map(|c| *c.0).collect();
        for key in gone {
            let c = self.copies.remove(&key).expect("the same");
            if !self.open.contains_key(&c.file) {
                os.close(c.file);
            }
            machine.goes_through.remove(&c.node);
            if let Ok(name) = machine.disk.name(&c.path) {
                _ = machine.disk.unlink(name, false, 0);
            }
            machine.disk.release_inode(c.node);
        }
    }
}

fn about_path(machine: &Machine, os: &mut dyn Posix, who: (u32, u32), path: &[u8], call: &PathCall) -> Known {
    let other = |b: &Bytes| Files::path(machine, who, b).ok_or("EROFS");
    let does = match call {
        PathCall::MakeDirectory(mode) => DirOp::MakeDirectory(*mode),
        PathCall::Remove { directory } => DirOp::Remove { directory: *directory },
        PathCall::Rename(to) => DirOp::Rename(other(to)?),
        PathCall::Link(to) => DirOp::Link(other(to)?),
        PathCall::MakeLink { to, .. } => DirOp::MakeLink(bytes_of(machine, who, to)),
        PathCall::LinkTo => return os.link_to(path).map(Answer::Bytes),
        // The JDK then copies it by itself.
        PathCall::Clone(_) => return Err("EOPNOTSUPP"),
        PathCall::Mode(mode) => return os.set_mode(FileTarget::Path(path), *mode).map(|()| Answer::Done),
        PathCall::Owner { user, group, itself } => {
            let of = if *itself { FileTarget::Itself(path) } else { FileTarget::Path(path) };
            return os.set_owner(of, *user, *group).map(|()| Answer::Done);
        }
        PathCall::Time { itself: true, .. } => return Err("EOPNOTSUPP"),
        PathCall::Time { at, .. } => return os.set_time(FileTarget::Path(path), *at).map(|()| Answer::Done),
        PathCall::May(what) => return os.may(path, *what).map(|()| Answer::Done),
        PathCall::Space => {
            let (free, all) = os.space(path)?;
            return Ok(Answer::Words(vec![(free / PAGE) as i64, (all / PAGE) as i64]));
        }
        PathCall::Real { must } => {
            return match os.real(path) {
                Ok(p) => Ok(Answer::Bytes(p)),
                Err(e) if *must => Err(e),
                Err(_) => Ok(Answer::Bytes(without_links(os, &String::from_utf8_lossy(path)).into_bytes())),
            }
        }
        PathCall::Move { .. } | PathCall::Attributes(_) => return Err("EINVAL"),
    };
    os.does(path, &does).map(|()| Answer::Done)
}

/// So many at the most, in one go.
fn read(os: &mut dyn Posix, n: Number, max: u64, at: Option<u64>) -> Result<Vec<u8>, Error> {
    let mut most = max.min(MOST);
    if most > PAGE {
        // Programs ask for much more than there is. Files that the system makes up say that they have nothing.
        let about = os.stat(FileTarget::Open(n))?;
        most = most.min(about.size.max(1 << 16));
    }
    os.read(n, most as usize, at)
}

/// Of a path that leads nowhere, what there is of it without links.
fn without_links(os: &mut dyn Posix, path: &str) -> String {
    let (mut there, mut rest) = (path.trim_end_matches('/'), String::new());
    while let Some((above, name)) = there.rsplit_once('/') {
        if let Ok(real) = os.real(there.as_bytes()) {
            return plain(&format!("{}{rest}", String::from_utf8_lossy(&real)));
        }
        (there, rest) = (above, format!("/{name}{rest}"));
    }
    plain(path)
}
