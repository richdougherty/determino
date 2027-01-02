//! The kernel's calls about files, and what else changes when one is written.

use super::*;
use crate::disk::{About, Device, Error, Owner, Place};
use crate::guest::{Answer, AttributeCall, Bytes, IoTarget, PathCall, Request};
use crate::memory::mapped::PAGE;
use crate::net::sockets::happens;
use crate::os::partial_io::Half;
use crate::quirks::Quirk;
use determino_base::clock::Clock;

const BY_NUMBER: &str = "/proc/self/fd/";

impl Machine {
    /// The calls about files. Each is one step, but for what a thread has done already of a read or a write: `half`.
    pub(super) fn file(&mut self, p: u32, t: u32, r: Request, half: Option<Half>) -> Result<Answer, Error> {
        let now = self.clocks.read(&self.counter, Clock::Real);
        match r {
            Request::Open { path, flags, mode } => self.open(p, t, &path, flags, mode, now),
            Request::Read { fd, max, at } => self.read(p, fd, max, at, half),
            Request::Scatter { fd, from, count } => {
                let places = self.processes[p as usize].parts(t, from, count);
                let max = places.iter().map(|l| l.1).sum::<u64>().min(i32::MAX as u64) as u32;
                let Answer::Bytes(bytes) = self.file(p, t, Request::Read { fd, max, at: None }, half)? else {
                    unreachable!("it read")
                };
                Ok(net_calls::in_parts(places, bytes))
            }
            Request::Write { fd, bytes, at } => self.write((p, t), fd, &bytes, at, half, now),
            Request::Seek { fd, to, from } => {
                let o = self.open.get_mut(&self.number(p, fd)?).expect("the same");
                let place = o.place().ok_or("ESPIPE")?;
                if let Place::Device(_) = place {
                    return Ok(Answer::Word(0));
                }
                let base = match from {
                    0 => 0,
                    1 => o.at as i64,
                    // Ext4 keeps the names in the order of their hashes, and where a directory ends is past the last one.
                    _ if to == 0 && self.disk.ends_by_hash(place) => {
                        o.at = i64::MAX as u64;
                        return Ok(Answer::Word(i64::MAX));
                    }
                    _ => self.disk.bytes(place)?.len() as i64,
                };
                let to = base.checked_add(to).and_then(|n| u64::try_from(n).ok());
                o.at = to.filter(|n| *n <= self.disk.longest()).ok_or("EINVAL")?;
                Ok(Answer::Word(o.at as i64))
            }
            Request::Left { fd, by_ioctl } => {
                let o = &self.open[&self.number(p, fd)?];
                let Some(place) = o.place() else {
                    let typed = self.typed.len();
                    return Ok(Answer::Word(self.terminal.as_ref().map_or(typed, |t| t.available(typed)) as i64));
                };
                if by_ioctl && matches!(place, Place::Device(Device::Random | Device::Urandom)) {
                    return Err("EINVAL");
                }
                Ok(Answer::Word((self.disk.bytes(place)?.len() as i64 - o.at as i64).max(0)))
            }
            Request::Resize { fd, size } => {
                let n = self.number(p, fd)?;
                let o = &self.open[&n];
                match o.place().cloned() {
                    Some(Place::Node(f)) if o.flags & 3 != 0 && self.disk.directory(f).is_none() => {
                        self.disk.allows(size)?;
                        if !self.disk.fits_size(f, size as usize) {
                            return Err("ENOSPC");
                        }
                        let shorter = self.disk.bytes(&Place::Node(f))?.len() > size as usize;
                        self.may_cut(&Place::Node(f), self.rules().opens_are_shared && shorter)?;
                        let by = self.open[&n].by.clone();
                        self.resizes(f, size as usize, now);
                        self.open.get_mut(&n).expect("the same").wrote = self.rules().told_of_writes_at_close;
                        self.tells_change(f, by, happens::WRITTEN);
                        Ok(Answer::Done)
                    }
                    _ => Err("EINVAL"),
                }
            }
            Request::Mode { fd, mode } => match self.open[&self.number(p, fd)?].place().cloned() {
                Some(Place::Node(f)) => {
                    self.has(f)?;
                    let by = self.open[&self.number(p, fd)?].by.clone();
                    self.disk.set_mode(f, mode);
                    self.tells_change(f, by, happens::ABOUT);
                    Ok(Answer::Done)
                }
                Some(Place::Device(_)) => Err("EPERM"),
                None => Err("EINVAL"),
                _ => Err("EROFS"),
            },
            Request::Owner { fd, user, group } => {
                let open = &self.open[&self.number(p, fd)?];
                let (place, by) = (open.place().cloned(), open.by.clone());
                match place {
                    Some(place) => self.gives(&place, user, group, by)?,
                    None if user.or(group).is_some() => return Err("EINVAL"),
                    None => {}
                }
                Ok(Answer::Done)
            }
            Request::Changed { fd, at } => match self.open[&self.number(p, fd)?].place().cloned() {
                Some(Place::Node(f)) => {
                    self.has(f)?;
                    let by = self.open[&self.number(p, fd)?].by.clone();
                    self.disk.set_time(f, at);
                    self.tells_change(f, by, happens::ABOUT);
                    Ok(Answer::Done)
                }
                Some(Place::Device(_)) => Err("EPERM"),
                _ => Err("EROFS"),
            },
            Request::Attribute { of, call } => self.attribute(p, t, of, call),
            Request::Sync { fd, contents_only, full } => {
                let full = full || self.always_flushes(p);
                match self.open.get_mut(&self.number(p, fd)?) {
                    Some(Open { thing: Thing::File(Place::Node(f)), told, by, wrote, .. }) => {
                        let (f, wrote) = (*f, std::mem::take(wrote).then(|| by.clone()).flatten());
                        if full {
                            self.disk.full_sync(f);
                        } else {
                            self.disk.sync(f, contents_only);
                        }
                        self.disk.take_write_error(f, Some(told))?;
                        self.tells_change(f, wrote, happens::WRITTEN);
                        Ok(Answer::Done)
                    }
                    Some(Open { thing: Thing::File(Place::Jdk(_)), .. }) => Ok(Answer::Done),
                    _ => Err("EINVAL"),
                }
            }
            Request::Map { of, from, count, writes, private } => self.map(p, t, of, (from, count), writes, private),
            Request::Unmap { at, count } => {
                let space = &mut self.processes[p as usize].memory.space;
                let of = space.files().find(|f| f.0 <= at && f.1.parts.contains(&(at - f.0, count)));
                let of = of.and_then(|f| f.1.of.clone());
                if !space.unmap(at, count) {
                    return Err("EINVAL");
                }
                self.processes[p as usize].maps(t, at, None);
                if let Some(Place::Node(n)) = of {
                    self.unless_used(n);
                }
                Ok(Answer::Done)
            }
            Request::SyncMapped { at, count } => self.sync_mapped(p, at, count),
            Request::Close { fd } => self.close(p, fd),
            Request::LingersUntil(n) => {
                let socket = self.sockets.sockets.get(&(n as u32).wrapping_sub(1));
                Ok(Answer::Word(socket.and_then(|s| s.lingers).unwrap_or(0)))
            }
            Request::Lingers { socket, .. } => {
                self.sockets.has_lingered((socket as u32).wrapping_sub(1));
                Ok(Answer::Done)
            }
            Request::LinkOf { fd } => match self.open[&self.number(p, fd)?].place() {
                Some(Place::Node(n)) if self.disk.is_link(*n) => {
                    let to = String::from_utf8_lossy(self.disk.bytes(&Place::Node(*n))?).into_owned();
                    Ok(Answer::Bytes(crate::os::windows::to_windows_link(&to).into_bytes()))
                }
                _ => Err("ENOLINK"),
            },
            Request::PathOf { fd } => match self.open[&self.number(p, fd)?].place() {
                Some(Place::Node(n)) => {
                    let path = self.disk.path_of(*n).ok_or("ENOENT")?;
                    Ok(Answer::Bytes(self.disk.absolute(&path).into_bytes()))
                }
                Some(Place::Jdk(path)) => {
                    Ok(Answer::Bytes(self.disk.absolute(&self.disk.library_path(path)).into_bytes()))
                }
                _ => Err("EINVAL"),
            },
            Request::Stat(of) => Ok(match of {
                IoTarget::Path(path) => {
                    let path = match self.system {
                        System::Linux => self.path_given(p, t, &path)?,
                        System::Mac | System::Windows => self.processes[p as usize].whole(self.raw(p, t, &path)),
                    };
                    self.disk.asked(&path, None)?.into()
                }
                IoTarget::Itself(path) => {
                    let place = self.disk.find_nofollow(&self.path_given(p, t, &path)?)?;
                    self.disk.asked_of(&place)?.into()
                }
                IoTarget::Number(fd) => match self.open[&self.number(p, fd)?].place() {
                    None => Answer::About(About::of(vec![0o020620, 0, 1, 0, 0])),
                    Some(place) => Answer::About(self.disk.about(place)),
                },
            }),
            Request::List(path) => {
                // `opendir` has it open for a moment at least; but who has it open already needs no other number.
                if !self.raw(p, t, &path).starts_with(BY_NUMBER) {
                    self.may_open(p, 1)?;
                }
                let folder = self.path_given(p, t, &path)?;
                let place = self.disk.find(&folder)?;
                let names = self.disk.listed(&place).ok_or("ENOTDIR")?;
                self.may(&place, 4)?;
                Ok(Answer::Names(names, Vec::new()))
            }
            Request::Streams(path) => {
                let place = self.disk.find(&self.path_given(p, t, &path)?)?;
                let names = match place {
                    Place::Node(n) => self.disk.stream_names(n),
                    Place::Jdk(_) | Place::Device(_) => Vec::new(),
                };
                Ok(Answer::Names(names, Vec::new()))
            }
            Request::CopyStreams { fd, to } => {
                let node = |fd| match self.open[&self.number(p, fd)?].place() {
                    Some(Place::Node(n)) => Ok(Some(*n)),
                    _ => Ok::<_, Error>(None),
                };
                if let (Some(from), Some(to)) = (node(fd)?, node(to)?) {
                    self.disk.copy_streams(from, to, now);
                }
                Ok(Answer::Done)
            }
            Request::Find(path) => self.names_like(p, t, &path),
            Request::Path { path, call } => self.path_call(p, t, &path, call, now),
            r => unreachable!("not about files: {r:?}"),
        }
    }

    fn raw(&self, p: u32, t: u32, b: &Bytes) -> String {
        String::from_utf8_lossy(&self.processes[p as usize].bytes(t, b)).into_owned()
    }

    /// A path as the disk has it, from what the process gave.
    pub(crate) fn path_given(&self, p: u32, t: u32, b: &Bytes) -> Result<String, Error> {
        self.path_named(p, self.raw(p, t, b))
    }

    /// The same of its text. As on Linux, `/proc/self/fd/` with the number of an open directory leads into that one,
    /// whatever its name is by now.
    pub(super) fn path_named(&self, p: u32, path: String) -> Result<String, Error> {
        let process = &self.processes[p as usize];
        let path = self.disk.here(&process.whole(path))?;
        let Some(below) = path.strip_prefix(BY_NUMBER).filter(|_| self.system == System::Linux) else {
            return Ok(path);
        };
        let (fd, name) = below.split_once('/').unwrap_or((below, ""));
        let open = fd.parse().ok().and_then(|fd| process.number(fd)).ok_or("ENOENT")?;
        let above = match self.open[&open].place() {
            Some(Place::Node(n)) => self.disk.path_of(*n).ok_or("ENOENT")?,
            Some(Place::Jdk(path)) => self.disk.library_path(path),
            Some(Place::Device(Device::Folder)) => "/dev".into(),
            _ => return Err("ENOTDIR"),
        };
        Ok(format!("{}/{name}", above.trim_end_matches('/')))
    }

    /// Which open file a process means.
    fn number(&self, p: u32, fd: u32) -> Result<u32, Error> {
        self.processes[p as usize].number(fd).ok_or("EBADF")
    }

    /// The same, but who is in the middle of a read or a write goes on with the file that it began with.
    fn number_or(&self, p: u32, fd: u32, half: &Option<Half>) -> Result<u32, Error> {
        half.as_ref().map_or_else(|| self.number(p, fd), |h| Ok(h.open))
    }

    /// Whether each flush goes through the drive's own memory, though the system's call doesn't: see the quirk.
    fn always_flushes(&self, p: u32) -> bool {
        self.rules().flush_skips_the_drive && !self.processes[p as usize].has(Quirk::MacosSync)
    }

    fn open(&mut self, p: u32, t: u32, path: &Bytes, flags: u32, mode: u32, now: i64) -> Result<Answer, Error> {
        let path = self.path_given(p, t, path)?;
        if !matches!(self.disk.find(&path), Ok(place) if is_of_the_jvm(&place)) {
            self.may_open(p, 1)?;
        }
        if self.is_terminal(&path) {
            return Ok(Answer::Word(self.leads_to(p, Thing::Console, flags)? as i64));
        }
        if self.rules().opens_are_shared {
            if let Ok(place) = self.disk.find(&path) {
                if flags & flags::NO_DIRECTORY != 0 && self.disk.bytes(&place).is_err() {
                    return Err("EACCES");
                }
                self.shares(&place, flags)?;
            }
        }
        let was_there = self.disk.find(&path).is_ok();
        if flags & 3 != 0 || !was_there {
            self.tells_directory(&path);
        }
        let place = self.place(&path, flags, (mode, self.processes[p as usize].umask), now)?;
        let by = self.name_in(&path);
        // It has been written now also if it was empty.
        if let (Place::Node(n), true) = (&place, was_there && flags & flags::CUT > 0) {
            self.resizes(*n, 0, now);
            self.tells_change(*n, by.clone(), happens::WRITTEN);
        }
        let fd = self.leads_to(p, Thing::File(place), flags)?;
        let n = self.processes[p as usize].number(fd).expect("it was given");
        self.open.get_mut(&n).expect("the same").by = by;
        Ok(Answer::Word(fd as i64))
    }

    fn read(&mut self, p: u32, fd: u32, max: u32, at: Option<u64>, half: Option<Half>) -> Result<Answer, Error> {
        let n = self.number_or(p, fd, &half)?;
        let o = &self.open[&n];
        if o.flags & 3 == flags::WRITE {
            return Err("EBADF");
        }
        let Some(place) = o.place() else {
            if let Some(t) = &mut self.terminal {
                return Ok(Answer::Bytes(t.read(&mut self.typed, max as usize)));
            }
            // A line at the most, as a terminal gives it.
            let line = self.typed.iter().position(|b| *b == b'\n').map_or(self.typed.len(), |n| n + 1);
            return Ok(Answer::Bytes(self.typed.drain(..line.min(max as usize)).collect()));
        };
        if let Place::Device(d) = *place {
            let mut bytes = vec![0; if d == Device::Null { 0 } else { max as usize }];
            if matches!(d, Device::Random | Device::Urandom) {
                bytes.iter_mut().for_each(|b| *b = self.random_byte());
            }
            return Ok(Answer::Bytes(bytes));
        }
        if at.is_some_and(|at| at.saturating_add(max as u64) > i64::MAX as u64) && self.rules().offsets_have_a_sign {
            return Err("EINVAL");
        }
        self.may_use(n, at.unwrap_or(o.at), max as u64, false)?;
        // Simple: all that there is and was asked for, never fewer; and a write writes all.
        let all = self.disk.bytes(place)?;
        let mut bytes = half.map_or(vec![], |h| h.read);
        let from = at.unwrap_or(o.at).saturating_add(bytes.len() as u64).min(all.len() as u64) as usize;
        bytes.extend_from_slice(&all[from..(from + max as usize - bytes.len()).min(all.len())]);
        if at.is_none() {
            self.open.get_mut(&n).expect("the same").at += bytes.len() as u64;
        }
        Ok(Answer::Bytes(bytes))
    }

    fn write(
        &mut self,
        (p, t): (u32, u32),
        fd: u32,
        bytes: &Bytes,
        at: Option<u64>,
        half: Option<Half>,
        now: i64,
    ) -> Result<Answer, Error> {
        let mut bytes = self.processes[p as usize].bytes(t, bytes);
        let n = self.number_or(p, fd, &half)?;
        let done = half.as_ref().map_or(0, |h| h.done as usize);
        let o = &self.open[&n];
        // They take it for a number below nought.
        if at.is_some_and(|at| at > i64::MAX as u64) && self.rules().offsets_have_a_sign {
            return Err("EINVAL");
        }
        let is_end = at == Some(u64::MAX) && self.rules().last_offset_is_the_end;
        let (ends, at) = (is_end || o.flags & flags::APPEND > 0, at.filter(|_| !is_end));
        if let (Some(place), true) = (o.place(), o.flags & 3 != 0) {
            let end = || self.disk.bytes(place).map_or(0, |b| b.len() as u64);
            let from = if ends { end() } else { at.unwrap_or(o.at) };
            self.may_use(n, from, bytes.len() as u64, true)?;
        }
        let always_flushes = self.always_flushes(p);
        let o = self.open.get_mut(&n).expect("a number leads somewhere");
        match &o.thing {
            Thing::File(Place::Device(Device::Full)) if o.flags & 3 != 0 => return Err("ENOSPC"),
            // Simple: what is written to the random ones changes nothing.
            Thing::File(Place::Device(_)) if o.flags & 3 != 0 => {}
            Thing::Console => {
                self.puts_on_console(&bytes);
                self.processes[p as usize].output.extend_from_slice(&bytes);
            }
            Thing::File(Place::Node(f)) if o.flags & 3 != 0 => {
                // To the end also with a place given: that is Linux's way and not POSIX's.
                let end = self.disk.bytes(&Place::Node(*f))?.len() as u64;
                let from = if ends { end } else { at.unwrap_or(o.at) };
                let from = half.as_ref().map_or(from, |h| h.from);
                let (f, was) = (*f, o.at);
                let rest = match self.disk.available_bytes(f, from + done as u64, bytes.len() - done) {
                    Err(_) if done > 0 => 0,
                    fits => fits?,
                };
                bytes.truncate(done + rest);
                let now = half.as_ref().map_or(now, |h| h.since);
                self.puts(f, from + done as u64, &bytes[done..], now, (p, t));
                let o = self.open.get_mut(&n).expect("the same");
                if at.is_none() && !bytes.is_empty() {
                    o.at = from + bytes.len() as u64;
                }
                if o.flags & flags::CONTENTS_SAFE > 0 {
                    self.disk.sync(f, o.flags & flags::ALL_SAFE != flags::ALL_SAFE);
                    if always_flushes {
                        self.disk.full_sync(f);
                    }
                }
                // Who is told of it doesn't go on in the file, but the bytes are there.
                let safe = match o.flags & flags::CONTENTS_SAFE > 0 {
                    true => self.disk.take_write_error(f, Some(&mut o.told)),
                    false => Ok(()),
                };
                if safe.is_err() {
                    o.at = was;
                }
                let by = o.by.clone();
                safe?;
                if !bytes.is_empty() {
                    match self.rules().told_of_writes_at_close {
                        true => self.open.get_mut(&n).expect("the same").wrote = true,
                        false => self.tells_change(f, by, happens::WRITTEN),
                    }
                }
            }
            _ => return Err("EBADF"),
        }
        Ok(Answer::Word(bytes.len() as i64))
    }

    /// Whether one of a file's attributes may be read (4) or changed (2). On Linux that hangs on what its name begins with, as
    /// seen on 6.18: `trusted.` and `security.` are root's, and the kernel has none without such a word.
    fn may_attribute(&self, place: &Place, name: &str, what: u32) -> Result<(), Error> {
        if self.system != System::Linux {
            return self.may(place, what);
        }
        let refused = Err(if what == 2 { "EPERM" } else { "ENODATA" });
        let kind = name.split_once('.').map(|(kind, rest)| (kind, rest.is_empty()));
        match kind {
            Some(("trusted" | "security", _)) if self.disk.user.user != 0 => return refused,
            Some(("system", _)) => return Err("EOPNOTSUPP"),
            // Only files and directories have them.
            Some(("user", _)) => {
                let Place::Node(n) = place else { return refused };
                if self.disk.nodes[n].mode & 0o170000 == 0o120000 {
                    return refused;
                }
                self.may(place, what)?;
            }
            Some(("trusted" | "security", _)) => {}
            _ => {
                self.may(place, what)?;
                return Err("EOPNOTSUPP");
            }
        }
        match kind {
            Some((_, true)) => Err("EINVAL"),
            _ => Ok(()),
        }
    }

    fn attribute(&mut self, p: u32, t: u32, of: IoTarget, call: AttributeCall) -> Result<Answer, Error> {
        if let AttributeCall::Get { name, .. } | AttributeCall::Set { name, .. } | AttributeCall::Remove { name } =
            &call
        {
            let count = self.raw(p, t, name).len();
            if self.system == System::Linux && !(1..=255).contains(&count) {
                return Err("ERANGE");
            }
        }
        let (place, by) = match &of {
            IoTarget::Number(fd) => {
                let open = &self.open[&self.number(p, *fd)?];
                (open.place().cloned().ok_or("EPERM")?, open.by.clone())
            }
            IoTarget::Path(path) => (self.disk.find(&self.path_given(p, t, path)?)?, None),
            IoTarget::Itself(path) => (self.disk.find_nofollow(&self.path_given(p, t, path)?)?, None),
        };
        let file = if let Place::Node(f) = place { Some(f) } else { None };
        let all = file.map_or(&[][..], |f| &self.disk.nodes[&f].attributes);
        let given = |bytes: Vec<u8>, most: u32| match most {
            0 => Ok(Answer::Word(bytes.len() as i64)),
            _ if bytes.len() > most as usize => Err("ERANGE"),
            _ => Ok(Answer::Bytes(bytes)),
        };
        let (name, value) = match call {
            AttributeCall::Names { most } => {
                let names = all.iter().flat_map(|a| a.0.bytes().chain([0])).collect();
                return given(names, most);
            }
            AttributeCall::Get { name, most } => {
                let name = self.raw(p, t, &name);
                self.may_attribute(&place, &name, 4)?;
                let found = file.and_then(|f| self.disk.nodes[&f].attribute(&name));
                return given(found.ok_or(self.rules().no_attribute)?.clone(), most);
            }
            AttributeCall::Set { name, value, new } => {
                let name = self.raw(p, t, &name);
                self.may_attribute(&place, &name, 2)?;
                let is_there = file.is_some_and(|f| self.disk.nodes[&f].attribute(&name).is_some());
                match new {
                    Some(true) if is_there => return Err("EEXIST"),
                    Some(false) if !is_there => return Err(self.rules().no_attribute),
                    _ => {}
                }
                (name, Some(self.processes[p as usize].bytes(t, &value)))
            }
            AttributeCall::Remove { name } => {
                let name = self.raw(p, t, &name);
                self.may_attribute(&place, &name, 2)?;
                (name, None)
            }
        };
        let f = file.ok_or("EROFS")?;
        self.disk.set_attribute(f, &name, value)?;
        self.tells_change(f, by, happens::ABOUT);
        Ok(Answer::Done)
    }

    fn map(
        &mut self,
        p: u32,
        t: u32,
        of: IoTarget,
        (from, count): (u64, u64),
        writes: bool,
        private: bool,
    ) -> Result<Answer, Error> {
        let place = match of {
            IoTarget::Path(path) | IoTarget::Itself(path) => self.disk.find(&self.path_given(p, t, &path)?)?,
            IoTarget::Number(fd) => {
                let o = &self.open[&self.number(p, fd)?];
                let mode = o.flags & 3;
                if mode == flags::WRITE || writes && !private && mode == 0 {
                    return Err("EACCES");
                }
                o.place().cloned().ok_or("ENODEV")?
            }
        };
        // Simple: Linux can map the one that gives noughts.
        if let Place::Device(_) = place {
            return Err("ENODEV");
        }
        let bytes = self.disk.bytes(&place).map_err(|_| "ENODEV")?;
        let count = if count == u64::MAX { bytes.len() as u64 } else { count };
        if count == 0 || !from.is_multiple_of(PAGE) {
            return Err("EINVAL");
        }
        let space = &mut self.processes[p as usize].memory.space;
        let of = if let (Place::Node(n), false) = (&place, private) { Some(*n) } else { None };
        let at = space.map(place, bytes, self.disk.jdk.as_ref(), private, (from, count)).ok_or("ENOMEM")?;
        self.processes[p as usize].maps(t, at, Some(count));
        // Each that has it has to know that others' stores come. Simple: from then on that holds for all its files.
        let has = |p: &&mut Process| of.is_some_and(|n| p.memory.space.file(n).is_some());
        if self.processes.iter_mut().filter(has).count() > 1 {
            self.processes.iter_mut().filter(has).for_each(|p| p.memory.shares_files());
        }
        Ok(Answer::Words(vec![at as i64, count as i64]))
    }

    fn sync_mapped(&mut self, p: u32, at: u64, count: u64) -> Result<Answer, Error> {
        let space = &self.processes[p as usize].memory.space;
        let of = space.files().find(|f| f.1.parts.iter().any(|p| f.0 + p.0 <= at && at < f.0 + p.0 + p.1));
        let (start, file) = of.ok_or("ENOMEM")?;
        if let Some(Place::Node(n)) = file.of {
            let from = at - start;
            if self.rules().flushes_mapped_files_whole {
                self.disk.sync(n, false);
                return Ok(Answer::Done);
            }
            self.disk.sync_part(n, (from / PAGE * PAGE, (from + count).next_multiple_of(PAGE)));
            if self.always_flushes(p) {
                self.disk.full_sync(n);
            }
            // Simple: the first who has it open here knows what the mapping was told.
            let numbers = &self.processes[p as usize].numbers;
            let is_mine = |i: &u32, o: &Open| numbers.contains(&Some(*i)) && o.place() == Some(&Place::Node(n));
            let mine = self.open.iter_mut().find(|(i, o)| is_mine(i, o));
            self.disk.take_write_error(n, mine.map(|(_, o)| &mut o.told))?;
        }
        Ok(Answer::Done)
    }

    fn close(&mut self, p: u32, fd: u32) -> Result<Answer, Error> {
        let n = self.number(p, fd)?;
        let was = &self.open[&n];
        if let (Thing::Socket(s), true) = (&was.thing, was.flags & flags::NO_WAIT != 0) {
            if self.sockets.refuses_to_close(*s) {
                // The JDK has forgotten the number by then, so it stays open.
                return Err("EAGAIN");
            }
        }
        self.processes[p as usize].numbers[fd as usize] = None;
        self.gives_up(p, fd, n);
        if self.rules().close_wakes_all {
            self.closes_at_once(p, n);
        }
        let was = &self.open[&n];
        let (socket, waits) = (was.thing.clone(), was.flags & flags::NO_WAIT == 0);
        self.closed(n);
        let now = self.now();
        Ok(match socket {
            Thing::Socket(s) if self.sockets.lingers(s, waits, now) => Answer::Word(s as i64 + 1),
            _ => Answer::Done,
        })
    }

    /// The one of that name, or, if the path ends in a star, all in a directory: Windows asks so.
    fn names_like(&mut self, p: u32, t: u32, path: &Bytes) -> Result<Answer, Error> {
        let path = self.processes[p as usize].whole(self.raw(p, t, path));
        let what = |place: &Place| self.disk.stat(place);
        let Some(folder) = path.strip_suffix('*') else {
            let here = self.disk.here(&path)?;
            let place = self.disk.find_nofollow(&here)?;
            // It is found by its name, though no list has it. What is the JDK's has the name that it was asked by.
            if let Place::Device(_) | Place::Jdk(_) = place {
                let name = here.trim_end_matches('/').rsplit('/').next().unwrap_or_default().to_string();
                return Ok(Answer::Names(vec![name], vec![what(&place)]));
            }
            self.is_searched(here.trim_end_matches('/').rsplit_once('/').map_or("", |h| h.0))?;
            let name = match self.disk.name(&here) {
                Ok((d, name)) => self.disk.stored_name(d, name),
                Err(_) => String::new(),
            };
            return Ok(Answer::Names(vec![name], vec![what(&place)]));
        };
        let folder = self.disk.here(folder)?;
        let folder = if folder == "/" { &folder } else { folder.trim_end_matches('/') };
        self.is_searched(folder)?;
        // It says that the path is wrong if the directory isn't there, too.
        let place = self.disk.find(folder).map_err(|e| if e == "ENOENT" { "ENOTDIR" } else { e })?;
        let mut names = self.disk.listed(&place).ok_or("ENODIRECTORY")?;
        if place != Place::Node(crate::disk::ROOT) {
            names.splice(0..0, [".".to_string(), "..".to_string()]);
        }
        let all = names.iter().map(|n| Ok(what(&self.disk.find_nofollow(&format!("{folder}/{n}"))?)));
        let all = all.collect::<Result<_, Error>>()?;
        if names.is_empty() {
            return Err("ENOENT");
        }
        Ok(Answer::Names(names, all))
    }

    /// Names are looked for in a directory, or by a link that says that it leads to one.
    fn is_searched(&self, folder: &str) -> Result<(), Error> {
        match self.disk.find_nofollow(folder) {
            Ok(Place::Node(n)) if self.disk.is_link(n) && !self.disk.links_directory(n) => Err("ENODIRECTORY"),
            _ => Ok(()),
        }
    }

    /// What is asked of a path, without opening it.
    fn path_call(&mut self, p: u32, t: u32, path: &Bytes, call: PathCall, now: i64) -> Result<Answer, Error> {
        let path = self.processes[p as usize].whole(self.raw(p, t, path));
        if let PathCall::Real { must } = call {
            return Ok(self.disk.asked(&path, Some(must))?.into());
        }
        let path = self.path_named(p, path)?;
        match call {
            PathCall::May(what) => {
                let place = self.disk.find(&path)?;
                self.may(&place, what)?;
            }
            PathCall::Space => {
                self.disk.find(&path)?;
                let (free, all) = self.disk.space();
                return Ok(Answer::Words(vec![free as i64, all as i64]));
            }
            PathCall::MakeDirectory(mode) => {
                let (d, name) = self.new_name(&path)?;
                self.disk.fits_directory()?;
                self.tells_directory(&path);
                let umask = self.processes[p as usize].umask;
                self.disk.make((d, name), true, mode & !umask, now);
                self.tells((d, name), happens::MADE, true);
            }
            PathCall::Remove { directory } => {
                let name = self.old_name(&path)?;
                let mut as_directory = directory;
                if let (true, Ok(Place::Node(n))) = (self.rules().guards_removal, self.disk.find_nofollow(&path)) {
                    self.may_go(n)?;
                    if self.disk.nodes[&n].mode & 0o200 == 0 {
                        return Err("EACCES");
                    }
                    // A link to a directory goes as a directory does.
                    if self.disk.is_link(n) {
                        if self.disk.links_directory(n) != directory {
                            return Err(if directory { "ENODIRECTORY" } else { "EACCES" });
                        }
                        as_directory = false;
                    }
                }
                let n = self.disk.unlink(name, as_directory, now)?;
                self.reports_end(name, n);
                self.unless_used(n);
                self.tells(name, happens::REMOVED, directory);
            }
            PathCall::Rename(to) => {
                let to_path = self.path_given(p, t, &to)?;
                let dots = self.rules().renames_dots;
                let busy = |e| if e == "EINVAL" { dots } else { e };
                self.disk.name(&path).and(self.disk.name(&to_path)).map_err(busy)?;
                let (from, to) = (self.old_name(&path)?, self.in_directory(&to_path)?);
                let n = self.disk.find_nofollow(&path)?;
                let is_same = self.disk.find_nofollow(&path).ok() == self.disk.find_nofollow(&to_path).ok();
                let old = self.disk.rename(from, to, now)?;
                if let (Place::Node(n), false) = (n, is_same) {
                    self.tells_rename(n, from, to);
                }
                if let Some(old) = old {
                    self.tells_change(old, None, happens::ABOUT);
                    self.unless_used(old);
                }
            }
            PathCall::Link(to) => {
                let to = self.path_given(p, t, &to)?;
                let leads = self.rules().links_the_target;
                let place = if leads { self.disk.find(&path) } else { self.disk.find_nofollow(&path) };
                let Place::Node(n) = place? else { return Err("EXDEV") };
                let to = self.new_name(&to)?;
                self.disk.link(n, to, now)?;
                self.tells(to, happens::MADE, false);
            }
            PathCall::MakeLink { to, directory } => {
                let mut to = self.raw(p, t, &to);
                if self.rules().links_know_directories {
                    to = crate::os::windows::to_disk_link(&to)?;
                }
                if to.is_empty() {
                    return Err("ENOENT");
                }
                let (d, name) = self.new_name(&path)?;
                let n = self.disk.make_link((d, name), &to, now);
                if self.rules().links_know_directories {
                    self.disk.set_mode(n, crate::os::windows::mode_of_link(directory));
                }
                self.tells((d, name), happens::MADE, false);
            }
            PathCall::LinkTo => {
                let place = self.disk.find_nofollow(&path)?;
                return match place {
                    Place::Node(n) if self.disk.is_link(n) => Ok(Answer::Bytes(self.disk.bytes(&place)?.into())),
                    Place::Node(_) | Place::Jdk(_) | Place::Device(_) => Err("EINVAL"),
                };
            }
            // The link is copied.
            PathCall::Clone(to) if self.rules().links_know_directories => {
                let to = self.path_given(p, t, &to)?;
                let place = self.disk.find_nofollow(&path)?;
                let Place::Node(n) = place else { return Err("EINVAL") };
                let leads = String::from_utf8_lossy(self.disk.bytes(&place)?).into_owned();
                let (at, mode) = (self.new_name(&to)?, self.disk.nodes[&n].mode);
                let new = self.disk.make_link(at, &leads, now);
                self.disk.set_mode(new, mode);
                self.tells(at, happens::MADE, false);
            }
            PathCall::Clone(to) => {
                let place = self.disk.find(&path)?;
                self.may(&place, 4)?;
                let Place::Node(n) = place else { return Err("EXDEV") };
                self.disk.bytes(&place)?;
                let to = self.path_given(p, t, &to)?;
                let to = self.in_directory(&to)?;
                if self.disk.has(to.0, to.1) {
                    return Err("EEXIST");
                }
                self.disk.copy(n, to, now);
            }
            // Windows's, which says what may be.
            PathCall::Move { to, replaces } => {
                let whole = self.path_given(p, t, &to)?;
                let (from, to) = (self.in_directory(&path)?, self.in_directory(&whole)?);
                let node = |name: &str| match self.disk.find_nofollow(name) {
                    Ok(Place::Node(n)) => Some(n),
                    _ => None,
                };
                let (n, old) = (node(&path).ok_or("ENOENT")?, node(&whole));
                self.may_go(n)?;
                self.holds_nothing_open(n)?;
                match old.filter(|o| *o != n) {
                    Some(_) if !replaces => return Err("EEXIST"),
                    Some(old) => self.may_be_replaced(old)?,
                    None => {}
                }
                let gone = self.disk.rename(from, to, now)?;
                if let Some(old) = gone {
                    self.tells(to, happens::REMOVED, false);
                    self.unless_used(old);
                }
                // Another case of the same name isn't told.
                if old != Some(n) {
                    self.tells_rename(n, from, to);
                }
            }
            PathCall::Real { .. } => unreachable!("answered already"),
            PathCall::Time { at, itself: true } => {
                let Place::Node(n) = self.disk.find_nofollow(&path)? else { return Err("EROFS") };
                self.has(n)?;
                let by = self.disk.name(&path).ok().map(|(d, name)| (d, name.to_string()));
                self.disk.set_time(n, at);
                self.tells_change(n, by, happens::ABOUT);
            }
            PathCall::Owner { user, group, itself } => {
                let place = if itself { self.disk.find_nofollow(&path)? } else { self.disk.find(&path)? };
                let by = match itself {
                    true => self.disk.name(&path).ok().map(|(d, name)| (d, name.to_string())),
                    false => self.name_in(&path),
                };
                self.gives(&place, user, group, by)?;
            }
            PathCall::Mode(_) | PathCall::Attributes(_) | PathCall::Time { .. } => {
                let Place::Node(n) = self.disk.find(&path)? else { return Err("EROFS") };
                self.has(n)?;
                let was = self.disk.nodes[&n].mode;
                match call {
                    PathCall::Mode(mode) => self.disk.set_mode(n, mode),
                    PathCall::Attributes(a) => {
                        let is_directory = self.disk.directory(n).is_some();
                        let mode = self.disk.nodes[&n].mode;
                        self.disk.set_mode(n, crate::os::windows::with_attributes(mode, is_directory, a));
                    }
                    PathCall::Time { at, .. } => self.disk.set_time(n, at),
                    _ => unreachable!("one of the three"),
                }
                // Windows doesn't tell of attributes that it has already.
                if !matches!(call, PathCall::Attributes(_)) || self.disk.nodes[&n].mode != was {
                    self.tells_change(n, self.name_in(&path), happens::ABOUT);
                }
            }
        }
        Ok(Answer::Done)
    }

    /// `chown`, by Linux's rule, which is macOS's too: root may give a file to anyone; and whoever has it may say that it is
    /// theirs, or of their group, or of the one that it is of. Simple: nobody is in a second group.
    fn gives(
        &mut self,
        place: &Place,
        user: Option<u32>,
        group: Option<u32>,
        by: Option<(crate::disk::Node, String)>,
    ) -> Result<(), Error> {
        if user.or(group).is_none() {
            return Ok(());
        }
        let Place::Node(n) = *place else {
            return Err(if matches!(place, Place::Device(_)) { "EPERM" } else { "EROFS" });
        };
        let (who, was) = (self.disk.user, self.disk.nodes[&n].owner);
        let may = who.user == 0
            || who.user == was.user
                && user.is_none_or(|u| u == was.user)
                && group.is_none_or(|g| g == was.group || g == who.group);
        if !may {
            return Err("EPERM");
        }
        self.disk.set_owner(n, Owner { user: user.unwrap_or(was.user), group: group.unwrap_or(was.group) });
        self.tells_change(n, by, happens::ABOUT);
        Ok(())
    }

    /// What `open` opens: finds it, or makes it. A new file's mode has nothing of `umask`.
    pub(crate) fn place(
        &mut self,
        path: &str,
        flags: u32,
        (mode, umask): (u32, u32),
        now: i64,
    ) -> Result<Place, Error> {
        let writes = flags & 3 != 0 || flags & flags::CUT > 0;
        // A new file isn't made where a link leads, but one that may be there already is.
        let is_new = flags & flags::MAKE > 0 && flags & flags::NEW > 0;
        let any_name = self.rules().makes_names_with_a_slash;
        let given = path;
        let path = &self.disk.without_links(path, !is_new && flags & (flags::NO_LINK | flags::LINK_ITSELF) == 0)?;
        let place = match self.disk.find_nofollow(path) {
            Ok(Place::Device(d)) if is_new && self.rules().devices_can_be_made => Place::Device(d),
            Ok(_) if is_new => return Err("EEXIST"),
            Ok(Place::Node(n)) if self.disk.is_link(n) && flags & flags::LINK_ITSELF > 0 => return Ok(Place::Node(n)),
            Ok(Place::Node(n)) if self.disk.is_link(n) => return Err("ELOOP"),
            // Only a directory could be named so.
            Err("ENOENT") if flags & flags::MAKE > 0 && !any_name && given.ends_with('/') => {
                return Err("EISDIR");
            }
            Err("ENOENT") if flags & flags::MAKE > 0 && (any_name || !given.ends_with("/.")) => {
                let name = self.in_directory(path)?;
                let new = self.disk.make(name, false, mode & !umask, now);
                self.tells(name, happens::MADE, false);
                return Ok(Place::Node(new));
            }
            found => found?,
        };
        self.disk.leads_as_it_says(given, &place)?;
        let is_directory = self.disk.bytes(&place).is_err();
        let anew = self.rules().hidden_files_stay && flags & flags::MAKE > 0 && flags & flags::CUT > 0;
        if anew && matches!(place, Place::Node(n) if crate::os::windows::is_hidden(self.disk.nodes[&n].mode)) {
            return Err("EACCES");
        }
        if is_directory && writes {
            return Err("EISDIR");
        }
        if !is_directory && flags & flags::DIRECTORY > 0 {
            return Err("ENOTDIR");
        }
        self.may(&place, if flags & 3 != flags::WRITE { 4 } else { 0 } | if writes { 2 } else { 0 })?;
        match place {
            Place::Node(n) if self.disk.nodes[&n].mode & 0o170000 == 0o140000 => {
                self.rules().opens_sockets.map_or(Ok(place), Err)
            }
            Place::Node(_) | Place::Jdk(_) | Place::Device(_) => Ok(place),
        }
    }

    /// A name to be made. That it is taken comes before that the directory may not be written to.
    pub(crate) fn new_name<'a>(&self, path: &'a str) -> Result<(crate::disk::Node, &'a str), Error> {
        if let Ok(place) = self.disk.find_nofollow(path) {
            let is_root = place == Place::Node(crate::disk::ROOT);
            (self.rules().name_is_taken)(is_root).map_or(Ok(()), Err)?;
        }
        let (d, name) = self.in_directory(path)?;
        if self.disk.has(d, name) {
            return Err("EEXIST");
        }
        Ok((d, name))
    }

    /// A name to be taken away. That there is none comes before that the directory may not be written to.
    pub(super) fn old_name<'a>(&self, path: &'a str) -> Result<(crate::disk::Node, &'a str), Error> {
        self.disk.name(path)?;
        if self.rules().looks_at_name_first {
            self.disk.find_nofollow(path)?;
        }
        self.in_directory(path)
    }

    /// A name to be made or taken away, in a directory that may be written to.
    pub(crate) fn in_directory<'a>(&self, path: &'a str) -> Result<(crate::disk::Node, &'a str), Error> {
        let (d, name) = self.disk.name(path)?;
        if self.disk.directory(d).is_none() {
            return Err("ENOTDIR");
        }
        self.may(&Place::Node(d), 2)?;
        Ok((d, name))
    }

    pub(crate) fn may(&self, p: &Place, what: u32) -> Result<(), Error> {
        let may = match p {
            Place::Node(n) => self.disk.lets(*n, what),
            Place::Jdk(_) | Place::Device(Device::Folder) => 5 & what == what,
            Place::Device(_) => 6 & what == what,
        };
        may.then_some(()).ok_or("EACCES")
    }

    /// Only whoever has a file, and root, may say who may do what with it, or when it was changed.
    fn has(&self, n: crate::disk::Node) -> Result<(), Error> {
        let user = self.disk.user.user;
        let may = self.system.is_windows() || user == 0 || user == self.disk.nodes[&n].owner.user;
        may.then_some(()).ok_or("EPERM")
    }

    /// A file that has lost a name goes, if that was the last and nobody has it open.
    pub(super) fn unless_used(&mut self, n: crate::disk::Node) {
        let is_used = |n: crate::disk::Node| {
            self.processes.iter().any(|p| p.memory.space.file(n).is_some())
                || self.open.values().any(|o| o.place() == Some(&Place::Node(n)))
        };
        // Whoever has one of its streams open has the file.
        let (nodes, whole) = (&self.disk.nodes, |f: &crate::disk::File| f.streams.values().any(|s| *s == n));
        let mut nodes_of_streams = nodes.iter().filter(|_| self.rules().has_streams);
        let n = nodes_of_streams.find(|(_, f)| f.names == 0 && whole(f)).map_or(n, |(n, _)| *n);
        let streams = nodes.get(&n).map_or(vec![], |f| f.streams.values().copied().collect());
        if !is_used(n) && !streams.into_iter().any(is_used) {
            self.disk.release_inode(n);
            if !self.sockets.changes.is_empty() && !self.disk.nodes.contains_key(&n) {
                self.tells_end(n);
            }
        }
    }

    // Files that processes have mapped into memory.

    /// Whether all is there that the thread would use of its memory.
    pub(super) fn reaches(&self, p: u32, r: &Request) -> bool {
        let space = &self.processes[p as usize].memory.space;
        let bytes = |b: &Bytes| match b {
            Bytes::At { from, count } => space.is_there(*from, *count as u64),
            Bytes::Parts { .. } | Bytes::Text { .. } | Bytes::Wide { .. } | Bytes::Own(_) | Bytes::Urgent(_) => true,
        };
        match r {
            Request::Load { at, size, .. } | Request::Store { at, size, .. } => space.is_there(*at, *size as u64),
            Request::Swap(s) => space.is_there(s.at, s.size as u64),
            Request::Fill { at, bytes } | Request::Put { at, bytes } => space.is_there(*at, bytes.len() as u64),
            Request::Write { bytes: b, .. } => bytes(b),
            _ => true,
        }
    }

    pub(super) fn is_mapped_by(&self, p: &Process, fd: u32) -> bool {
        let place = p.number(fd).and_then(|n| self.open[&n].place());
        matches!(place, Some(Place::Node(n)) if p.memory.space.file(*n).is_some())
    }

    /// What a step's stores changed of mapped files is in the files, and in the memory of who else has mapped them.
    #[inline]
    pub(crate) fn write_mapped_stores(&mut self) {
        for p in 0..self.processes.len() {
            if self.processes[p].memory.space.is_touched() {
                self.carries_over_from(p);
            }
        }
    }

    #[cold]
    pub(super) fn carries_over_from(&mut self, p: usize) {
        let now = self.clocks.read(&self.counter, Clock::Real);
        for (n, from, mut bytes) in self.processes[p].memory.space.take_touched() {
            let end = self.disk.bytes(&Place::Node(n)).map_or(0, |b| b.len() as u64);
            // After the end of the file its last page is memory, and nothing of the file's.
            bytes.truncate(end.saturating_sub(from) as usize);
            self.disk.write(n, from as usize, &bytes, now);
            self.shows(n, from, &bytes, (p as u32, None));
            if self.goes_through.contains(&n) {
                self.stored.push((n, from, bytes));
            }
        }
    }

    /// The real file that this one stands for was written by a call of this thread.
    pub(crate) fn copies_write(&mut self, n: crate::disk::Node, from: u64, bytes: &[u8], (p, t): (u32, u32)) {
        self.puts(n, from, bytes, self.clocks.read(&self.counter, Clock::Real), (p, t));
    }

    /// Whoever drives the world puts a file there, or a directory, as another process would: who has it mapped or watches it sees it.
    /// It is safe.
    pub fn put_file(&mut self, path: &str, bytes: Option<Vec<u8>>) -> Result<(), Error> {
        let was = match (self.disk.find(path), &bytes) {
            (Ok(Place::Node(n)), Some(_)) => self.disk.bytes(&Place::Node(n)).ok().map(|b| (n, b.len())),
            _ => None,
        };
        let Some(bytes) = bytes else { return self.disk.put_directory(path) };
        self.disk.put(path, bytes.clone())?;
        let Place::Node(n) = self.disk.find(path)? else { return Ok(()) };
        self.disk.set_time(n, self.clocks.read(&self.counter, Clock::Real));
        self.disk.is_put(n);
        if let Some((n, was)) = was {
            self.grows(n, was);
            self.shows(n, 0, &bytes, (u32::MAX, None));
        }
        let name = self.disk.name(path).ok().map(|(d, name)| (d, name.to_string()));
        if let (None, Some((d, name))) = (was, &name) {
            self.tells((*d, name), happens::MADE, false);
        }
        self.tells_change(n, name, happens::WRITTEN);
        Ok(())
    }

    /// What is in a directory is gone, and these files are there instead: none is a directory, and the paths are whole. Whoever has one
    /// open that is gone keeps it, as if it was deleted.
    pub fn replace_files(&mut self, directory: &str, files: BTreeMap<String, Option<Vec<u8>>>) -> Result<(), Error> {
        // What they took is free before the new ones need room.
        self.disk.clear(directory)?.into_iter().for_each(|n| self.unless_used(n));
        self.disk.fill(directory, files)
    }

    /// The real file has these bytes, whoever wrote them.
    pub(crate) fn copies_are(&mut self, n: crate::disk::Node, bytes: &[u8]) {
        if self.disk.bytes(&Place::Node(n)).is_ok_and(|b| b != bytes) {
            let now = self.clocks.read(&self.counter, Clock::Real);
            self.resizes(n, bytes.len(), now);
            self.disk.write(n, 0, bytes, now);
            self.shows(n, 0, bytes, (u32::MAX, None));
        }
    }

    /// These bytes of the file have changed: all who mapped it have them. By a call of this thread, or, without one, by
    /// a store in this process, which has them already.
    pub(super) fn shows(&mut self, n: crate::disk::Node, from: u64, bytes: &[u8], by: (u32, Option<u32>)) {
        for (p, process) in (0..).zip(&mut self.processes) {
            let thread = if p == by.0 { by.1 } else { None };
            if let (Some(at), false) = (process.memory.space.file(n), p == by.0 && by.1.is_none()) {
                match thread {
                    Some(_) => process.memory.kernel_stores(thread, at + from, bytes),
                    None => process.memory.other_process_stores(at + from, bytes),
                }
            }
        }
    }

    /// [`crate::disk::Disk::evict`], and whoever mapped the page has what the drive has.
    pub(crate) fn evicts(&mut self, n: crate::disk::Node, page: u32) -> bool {
        let Some((from, bytes)) = self.disk.evict(n, page) else { return false };
        self.shows(n, from as u64, &bytes, (u32::MAX, None));
        true
    }

    pub(super) fn resizes(&mut self, n: crate::disk::Node, size: usize, now: i64) {
        let was = self.disk.bytes(&Place::Node(n)).map_or(0, |b| b.len());
        self.disk.resize(n, size, now);
        self.grows(n, was);
    }

    /// The file had this size, and may have another now.
    pub(super) fn grows(&mut self, n: crate::disk::Node, was: usize) {
        let size = self.disk.bytes(&Place::Node(n)).map_or(0, |b| b.len());
        if size == was {
            return;
        }
        for process in &mut self.processes {
            if let Some((from, to)) = process.memory.space.resize(n, was as u64, size as u64) {
                process.memory.kernel_stores(None, from, &vec![0; (to - from) as usize]);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn where_a_directory_ends_is_past_all_hashes_on_ext4() {
        let mut m = crate::drive::empty_machine("m0");
        m.add_scripted("p", vec![]);
        m.disk.folder("/d").unwrap();
        let open = Request::Open { path: Bytes::Own(b"/d".to_vec()), flags: 0, mode: 0 };
        let Ok(Answer::Word(fd)) = m.file(0, 0, open, None) else { panic!("it doesn't open") };
        let end = Request::Seek { fd: fd as u32, to: 0, from: 2 };
        assert_eq!(m.file(0, 0, end, None), Ok(Answer::Word(i64::MAX)));
    }

    #[test]
    fn what_a_process_makes_lacks_the_modes_of_its_mask() {
        let mut m = crate::drive::empty_machine("m0");
        m.add_scripted("p", vec![]);
        let mut mask = |mode| m.serve(0, 0, Request::Umask(mode), 0).unwrap();
        assert_eq!([mask(0o022), mask(0o077)], [Answer::Word(0o022), Answer::Word(0o022)]);
        let flags = flags::MAKE | flags::WRITE;
        let open = Request::Open { path: Bytes::Own(b"/f".to_vec()), flags, mode: 0o666 };
        m.file(0, 0, open, None).unwrap();
        let Ok(Place::Node(f)) = m.disk.find("/f") else { panic!() };
        assert_eq!(m.disk.nodes[&f].mode & 0o777, 0o600);
    }

    /// As seen on Linux 6.18 with ext4.
    #[test]
    fn linux_looks_at_the_beginning_of_an_attributes_name() {
        let mut m = crate::drive::empty_machine("m0");
        m.add_scripted("p", vec![]);
        m.disk.put("/f", b"x".to_vec()).unwrap();
        m.disk.put("/l", b"x".to_vec()).unwrap();
        let Ok(Place::Node(l)) = m.disk.find("/l") else { panic!() };
        m.disk.nodes.get_mut(&l).unwrap().mode = 0o120777;
        let own = |b: &str| Bytes::Own(b.as_bytes().to_vec());
        let mut ask = |path: &str, call| m.file(0, 0, Request::Attribute { of: IoTarget::Path(own(path)), call }, None);
        let set = |name: &str, new| AttributeCall::Set { name: own(name), value: own("v"), new };
        let get = |name: &str| AttributeCall::Get { name: own(name), most: 9 };
        assert_eq!(ask("/f", set("user.a", Some(false))), Err("ENODATA"));
        assert_eq!(ask("/f", set("user.a", Some(true))), Ok(Answer::Done));
        assert_eq!(ask("/f", set("user.a", Some(true))), Err("EEXIST"));
        for (name, error) in [
            ("a", "EOPNOTSUPP"),
            ("system.a", "EOPNOTSUPP"),
            ("User.a", "EOPNOTSUPP"),
            ("user.", "EINVAL"),
            ("", "ERANGE"),
        ] {
            assert_eq!((ask("/f", set(name, None)), ask("/f", get(name))), (Err(error), Err(error)), "{name}");
        }
        assert_eq!(ask("/f", AttributeCall::Names { most: 99 }), Ok(Answer::Bytes(b"user.a\0".to_vec())));
        // Of a link itself.
        let mut ask = |call| m.file(0, 0, Request::Attribute { of: IoTarget::Itself(own("/l")), call }, None);
        assert_eq!((ask(set("user.a", None)), ask(get("user.a"))), (Err("EPERM"), Err("ENODATA")));
        m.disk.user = crate::disk::Owner { user: 1000, group: 1000 };
        let mut ask = |path: &str, call| m.file(0, 0, Request::Attribute { of: IoTarget::Path(own(path)), call }, None);
        for name in ["trusted.a", "security.a"] {
            assert_eq!((ask("/f", set(name, None)), ask("/f", get(name))), (Err("EPERM"), Err("ENODATA")), "{name}");
        }
    }
}
