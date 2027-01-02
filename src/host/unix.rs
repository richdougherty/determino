//! This computer's own system, as `std` has it, and `nix` where that has nothing. Nothing here is unsafe, so some of it is asked of the system's own commands, and what
//! can take long is done by threads.

use super::posix::*;
use crate::disk::Error;
use crate::net::sockets::{happens, Address};
use crate::os::flags;
use determino_base::ip::Ip;
use nix::errno::Errno;
use nix::fcntl::{fcntl, FcntlArg, FdFlag, AT_FDCWD};
use nix::libc;
use nix::sys::signal::{kill, Signal};
use nix::sys::socket::{bind, listen, setsockopt, socket, sockopt};
use nix::sys::socket::{AddressFamily, Backlog, SockFlag, SockType, SockaddrStorage};
use nix::sys::stat::{utimensat, UtimensatFlags};
use nix::sys::statvfs::statvfs;
use nix::sys::time::TimeSpec;
use nix::unistd::{access, AccessFlags, Pid};
use std::collections::BTreeMap;
use std::ffi::OsStr;
use std::fs::{self, File, FileTimes, Metadata, OpenOptions, Permissions};
use std::io::{self, ErrorKind, PipeWriter, Read, Seek, SeekFrom, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, Shutdown, SocketAddr, TcpListener, TcpStream, ToSocketAddrs, UdpSocket};
use std::os::fd::AsRawFd;
use std::os::unix::fs::{DirBuilderExt, FileExt, MetadataExt, OpenOptionsExt, PermissionsExt};
use std::os::unix::process::{CommandExt, ExitStatusExt};
use std::os::unix::{self, ffi::OsStrExt};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::mpsc::{channel, Receiver, RecvTimeoutError, Sender};
use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::{Duration, Instant, SystemTime};

const PIECE: usize = 1 << 16;
/// How often it is looked into a directory that is watched, at the most.
const LOOKS: Duration = Duration::from_millis(50);

/// A thread that waits in a call, and has to be woken to end.
struct Waiter {
    over: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
}

impl Waiter {
    /// `wakes` may fail, as a connection does when no more files can be opened: it is tried until the thread has ended.
    fn ends(&mut self, wakes: impl Fn()) {
        self.over.store(true, Ordering::SeqCst);
        if let Some(t) = self.thread.take() {
            while !t.is_finished() {
                wakes();
                let until = Instant::now() + LOOKS;
                while !t.is_finished() && Instant::now() < until {
                    std::thread::sleep(Duration::from_millis(1));
                }
            }
            _ = t.join();
        }
    }
}

enum There {
    File(Arc<File>),
    /// It is bound, and lets nobody in.
    Bound(TcpListener),
    Listener(Waiter, SocketAddr),
    Datagrams(Waiter, UdpSocket),
    /// It ends when this is dropped.
    Watched {
        _ends: Sender<()>,
    },
    /// Something that bytes come from, or go to, or both.
    Stream {
        own: Option<TcpStream>,
        goes_on: Option<Sender<()>>,
        /// It ends when this is dropped, after all that was sent.
        out: Option<Sender<Vec<u8>>>,
    },
}

impl Drop for There {
    fn drop(&mut self) {
        match self {
            There::Listener(w, at) => {
                let at = from_here(*at);
                w.ends(|| _ = TcpStream::connect_timeout(&at, Duration::from_secs(1)));
            }
            There::Datagrams(w, own) => {
                let at = own.local_addr().ok().map(from_here);
                w.ends(|| {
                    let any = if own.local_addr().is_ok_and(|a| a.is_ipv4()) { "127.0.0.1:0" } else { "[::1]:0" };
                    _ = at.map(|at| UdpSocket::bind(any)?.send_to(&[], at));
                });
            }
            // Wakes who reads. What waits to be written still is.
            There::Stream { own: Some(own), .. } => _ = own.shutdown(Shutdown::Read),
            There::File(_) | There::Bound(_) | There::Watched { .. } | There::Stream { .. } => {}
        }
    }
}

pub struct Here {
    began: Instant,
    next: Arc<AtomicU32>,
    all: BTreeMap<Number, There>,
    tells: Sender<Event>,
    events: Receiver<Event>,
    /// The next, which was waited for.
    early: Option<Event>,
    /// Accepted by a thread, and not told yet.
    came: Receiver<(Number, TcpStream)>,
    comes: Sender<(Number, TcpStream)>,
    /// Those of them whose turn hasn't come: nothing is read there before whoever asks knows of the connection.
    untold: BTreeMap<Number, TcpStream>,
}

/// An error by the name that POSIX has for it.
fn name_of(e: &io::Error) -> Error {
    let Some(n) = e.raw_os_error() else {
        return match e.kind() {
            ErrorKind::TimedOut => "ETIMEDOUT",
            ErrorKind::InvalidInput => "EINVAL",
            _ => "EIO",
        };
    };
    let system =
        if cfg!(target_os = "macos") { crate::disk::system::System::Mac } else { crate::disk::system::System::Linux };
    system.error_of(n as i64).unwrap_or("EIO")
}

fn told<T>(done: io::Result<T>) -> Result<T, Error> {
    done.map_err(|e| name_of(&e))
}

/// The call once more for as long as a signal interrupted it.
fn again<T>(mut call: impl FnMut() -> io::Result<T>) -> io::Result<T> {
    loop {
        match call() {
            Err(e) if e.kind() == ErrorKind::Interrupted => {}
            done => return done,
        }
    }
}

fn path(p: &[u8]) -> &Path {
    Path::new(OsStr::from_bytes(p))
}

fn time(at: i64) -> FileTimes {
    let far = Duration::from_nanos(at.unsigned_abs());
    let epoch = SystemTime::UNIX_EPOCH;
    FileTimes::new().set_modified(if at < 0 { epoch - far } else { epoch + far })
}

fn stat_of(m: &Metadata) -> Stat {
    let changed = m.mtime().saturating_mul(1_000_000_000).saturating_add(m.mtime_nsec());
    Stat {
        mode: m.mode(),
        file: (m.dev(), m.ino()),
        names: m.nlink(),
        size: m.size(),
        changed,
        user: m.uid(),
        group: m.gid(),
    }
}

/// Where who is at this address is reached from this computer.
fn from_here(mut a: SocketAddr) -> SocketAddr {
    if a.ip().is_unspecified() {
        a.set_ip(if a.is_ipv4() { Ipv4Addr::LOCALHOST.into() } else { Ipv6Addr::LOCALHOST.into() });
    }
    a
}

fn real(a: Address) -> SocketAddr {
    let ip: IpAddr = match a.ip {
        Ip::Four(ip) => Ipv4Addr::from(ip).into(),
        Ip::Six(..) => Ipv6Addr::from(a.ip.bytes()).into(),
    };
    SocketAddr::new(ip, a.port)
}

fn from_socket_addr(a: SocketAddr) -> Address {
    let ip = match a.ip().to_canonical() {
        IpAddr::V4(ip) => Ip::Four(ip.into()),
        IpAddr::V6(ip) => Ip::of_bytes(&ip.octets()).expect("sixteen"),
    };
    Address { ip, port: a.port() }
}

/// What a command says, without the line's end. None: it isn't there, or fails.
fn says(command: &str, words: &[&str]) -> Option<String> {
    let out = std::process::Command::new(command).args(words).stdin(Stdio::null()).output().ok()?;
    out.status.success().then(|| String::from_utf8_lossy(&out.stdout).trim_end().to_string())
}

/// The flags of `open` beside how it is read and written, from Linux's on x86 to this computer's.
fn flags_here(all: u32) -> i32 {
    const IS_ARM: bool = cfg!(any(target_arch = "aarch64", target_arch = "arm"));
    const ALL: [(u32, i32); 7] = if cfg!(target_os = "macos") {
        [
            (flags::MAKE, 0x200),
            (flags::NEW, 0x800),
            (flags::CUT, 0x400),
            (flags::ALL_SAFE, 0x80),
            (flags::CONTENTS_SAFE, 0x40_0000),
            (flags::DIRECTORY, 0x10_0000),
            (flags::NO_LINK, 0x100),
        ]
    } else {
        [
            (flags::MAKE, 0o100),
            (flags::NEW, 0o200),
            (flags::CUT, 0o1000),
            (flags::ALL_SAFE, 0o4010000),
            (flags::CONTENTS_SAFE, 0o10000),
            (flags::DIRECTORY, if IS_ARM { 0o40000 } else { 0o200000 }),
            (flags::NO_LINK, if IS_ARM { 0o100000 } else { 0o400000 }),
        ]
    };
    ALL.iter().filter(|a| all & a.0 == a.0).fold(0, |out, a| out | a.1)
}

/// What the JDK asks the system about the user, by the names that it has for that.
fn of_the_user() -> Vec<(String, String)> {
    let is_mac = cfg!(target_os = "macos");
    let variable = |name: &str| std::env::var(name).ok().filter(|v| !v.is_empty());
    let mut all = vec![];
    let mut has = |name: &str, value: Option<String>| all.extend(value.map(|v| (name.to_string(), v)));
    has("user_name", says("id", &["-un"]));
    has("group_name", says("id", &["-gn"]));
    has("user_id", says("id", &["-u"]));
    has("group_id", says("id", &["-g"]));
    has("user_home", variable("HOME"));
    has("os_version", if is_mac { says("sw_vers", &["-productVersion"]) } else { says("uname", &["-r"]) });
    has("java_io_tmpdir", variable("TMPDIR").filter(|_| is_mac));
    let locale = ["LC_ALL", "LC_MESSAGES", "LANG"].iter().find_map(|n| variable(n)).unwrap_or_default();
    let locale = locale.split(['.', '@']).next().unwrap_or_default();
    if let Some((language, country)) = locale.split_once('_') {
        has("display_language", Some(language.into()));
        has("display_country", Some(country.into()));
    }
    has("time_zone", variable("TZ").map(|z| z.trim_start_matches(':').to_string()).or_else(time_zone));
    all
}

/// By where `/etc/localtime` leads, or by Debian's file.
fn time_zone() -> Option<String> {
    let leads = fs::canonicalize("/etc/localtime").ok().map(|p| p.to_string_lossy().into_owned());
    let of_file = fs::read_to_string("/etc/timezone").ok().map(|z| z.trim().to_string()).filter(|z| !z.is_empty());
    of_file.or_else(|| leads.and_then(|p| p.split_once("zoneinfo/").map(|p| p.1.to_string())))
}

/// The address by which this computer speaks to others. Nothing is sent for that.
fn own_address() -> Option<u32> {
    let s = UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect("192.0.2.1:9").ok()?;
    match s.local_addr().ok()? {
        SocketAddr::V4(a) => Some(u32::from(*a.ip())),
        SocketAddr::V6(_) => None,
    }
}

impl Default for Here {
    fn default() -> Here {
        let ((tells, events), (comes, came)) = (channel(), channel());
        let (began, next, all) = (Instant::now(), Arc::new(AtomicU32::new(1)), BTreeMap::new());
        Here { began, next, all, tells, events, early: None, came, comes, untold: BTreeMap::new() }
    }
}

/// Reads there until its end, a piece each time that it is told to go on.
fn reads(n: Number, mut from: impl Read + Send + 'static, tells: Sender<Event>) -> Sender<()> {
    let (go_on, goes_on) = channel();
    std::thread::spawn(move || {
        let mut bytes = vec![0; PIECE];
        let end = loop {
            match from.read(&mut bytes) {
                Ok(0) => break None,
                Ok(count) => {
                    if tells.send(Event::Bytes(n, bytes[..count].to_vec())).is_err() || goes_on.recv().is_err() {
                        return;
                    }
                }
                Err(e) if e.kind() == ErrorKind::Interrupted => {}
                Err(e) => break Some(Failed(name_of(&e))),
            }
        };
        _ = tells.send(Event::End(n, end));
    });
    go_on
}

/// A name in a directory that is watched.
#[derive(Clone, PartialEq)]
struct Seen {
    file: u64,
    size: u64,
    /// When its contents changed, and when anything about it did.
    written: (i64, i64),
    changed: (i64, i64),
    is_directory: bool,
}

fn seen_in(directory: &Path) -> io::Result<BTreeMap<String, Seen>> {
    let mut all = BTreeMap::new();
    for e in fs::read_dir(directory)? {
        let e = e?;
        // It can be gone by now.
        let Ok(m) = e.metadata() else { continue };
        let seen = Seen {
            file: m.ino(),
            size: m.size(),
            written: (m.mtime(), m.mtime_nsec()),
            changed: (m.ctime(), m.ctime_nsec()),
            is_directory: m.is_dir(),
        };
        all.insert(e.file_name().to_string_lossy().into_owned(), seen);
    }
    Ok(all)
}

/// What must have happened between the two, in the order in which it was seen to: first who left, then the others by their time.
fn between(before: &BTreeMap<String, Seen>, after: &BTreeMap<String, Seen>) -> Vec<(String, u32)> {
    let kind = |s: &Seen| if s.is_directory { happens::IS_DIRECTORY } else { 0 };
    let has = |all: &BTreeMap<String, Seen>, name: &String, s: &Seen| all.get(name).is_some_and(|o| o.file == s.file);
    let left = before.iter().filter(|(name, s)| !has(after, name, s));
    let mut all: Vec<_> = left.map(|(name, s)| (name.clone(), happens::REMOVED | kind(s))).collect();
    let mut others: Vec<_> = after.iter().filter(|(name, s)| before.get(*name) != Some(s)).collect();
    others.sort_by_key(|(_, s)| s.changed);
    for (name, s) in others {
        let mut tells = |what: u32| all.push((name.clone(), what | kind(s)));
        match before.get(name).filter(|o| o.file == s.file) {
            // A directory's own time is that of the names in it, and nobody who watches the one above hears of them.
            Some(old) if s.is_directory && old.written != s.written => {}
            Some(old) if (old.size, old.written) != (s.size, s.written) => tells(happens::WRITTEN),
            Some(_) => tells(happens::ABOUT),
            None => {
                tells(happens::MADE);
                // One that was moved here has its old contents.
                if !s.is_directory && s.size > 0 && s.written == s.changed {
                    tells(happens::WRITTEN);
                }
            }
        }
    }
    all
}

/// Looks there again and again. A file that is made and removed between two looks isn't seen.
fn watches(n: Number, directory: PathBuf, mut seen: BTreeMap<String, Seen>, tells: Sender<Event>) -> Sender<()> {
    let (ends, ended) = channel();
    std::thread::spawn(move || {
        let mut took = Duration::ZERO;
        while ended.recv_timeout(LOOKS.max(took * 10)) == Err(RecvTimeoutError::Timeout) {
            let began = Instant::now();
            let Ok(now) = seen_in(&directory) else {
                _ = tells.send(Event::Changed(n, vec![(String::new(), happens::ENDED)]));
                return;
            };
            took = began.elapsed();
            let all = between(&seen, &now);
            if !all.is_empty() && tells.send(Event::Changed(n, all)).is_err() {
                return;
            }
            seen = now;
        }
    });
    ends
}

fn writes<W: Write + Send + 'static>(
    n: Number,
    mut to: W,
    tells: Sender<Event>,
    ends: impl FnOnce(W) + Send + 'static,
) -> Sender<Vec<u8>> {
    let (out, comes) = channel::<Vec<u8>>();
    std::thread::spawn(move || {
        for bytes in comes {
            if to.write_all(&bytes).is_err() {
                _ = tells.send(Event::Broke(n));
                return;
            }
            _ = tells.send(Event::Wrote(n, bytes.len()));
        }
        ends(to);
    });
    out
}

/// A connection, from now on.
fn carries(n: Number, own: TcpStream, tells: &Sender<Event>) -> io::Result<There> {
    // What is written comes in the pieces that the program made.
    _ = own.set_nodelay(true);
    let goes_on = reads(n, own.try_clone()?, tells.clone());
    let out = writes(n, own.try_clone()?, tells.clone(), |to| _ = to.shutdown(Shutdown::Write));
    Ok(There::Stream { own: Some(own), goes_on: Some(goes_on), out: Some(out) })
}

/// A part of a file, as `fcntl` wants it: `None` lets go of it. To the end where the numbers go that far.
fn part(from: u64, count: u64, shared: Option<bool>) -> libc::flock {
    let from = i64::try_from(from).unwrap_or(i64::MAX);
    let count = i64::try_from(count).ok().filter(|n| from.checked_add(*n).is_some_and(|end| end < i64::MAX));
    libc::flock {
        l_type: match shared {
            Some(true) => libc::F_RDLCK,
            Some(false) => libc::F_WRLCK,
            None => libc::F_UNLCK,
        } as libc::c_short,
        l_whence: libc::SEEK_SET as libc::c_short,
        l_start: from,
        l_len: count.unwrap_or(0),
        l_pid: 0,
    }
}

impl Here {
    fn number(&self) -> Number {
        self.next.fetch_add(1, Ordering::Relaxed)
    }

    fn has(&mut self, there: There) -> Number {
        let n = self.number();
        self.all.insert(n, there);
        n
    }

    fn file(&self, n: Number) -> Result<&File, Error> {
        match self.all.get(&n) {
            Some(There::File(f)) => Ok(f),
            _ => Err("EBADF"),
        }
    }

    fn asks(&self, asks: impl FnOnce() -> Event + Send + 'static) {
        let tells = self.tells.clone();
        std::thread::spawn(move || _ = tells.send(asks()));
    }
}

impl Posix for Here {
    fn about(&mut self) -> About {
        About {
            is_mac: cfg!(target_os = "macos"),
            host: says("uname", &["-n"]).unwrap_or("localhost".into()),
            ip: own_address(),
            ipv6: TcpListener::bind("[::1]:0").is_ok(),
            process: std::process::id() as i64,
            directory: std::env::current_dir().map_or("/".into(), |d| d.to_string_lossy().into_owned()),
            environment: std::env::vars_os()
                .map(|(name, value)| format!("{}={}", name.to_string_lossy(), value.to_string_lossy()))
                .collect(),
            properties: of_the_user(),
        }
    }

    fn clocks(&mut self) -> (u64, i64) {
        let real = SystemTime::now().duration_since(SystemTime::UNIX_EPOCH).map_or(0, |d| d.as_nanos() as i64);
        (self.began.elapsed().as_nanos() as u64, real)
    }

    fn random(&mut self, count: usize) -> Result<Vec<u8>, Error> {
        let mut bytes = vec![0; count];
        told(File::open("/dev/urandom").and_then(|mut f| f.read_exact(&mut bytes)))?;
        Ok(bytes)
    }

    fn open(&mut self, p: &[u8], flags: u32, mode: u32) -> Result<Number, Error> {
        let writes = flags & 3 != 0;
        let mut how = OpenOptions::new();
        how.read(flags & 3 != flags::WRITE).write(writes).append(writes && flags & flags::APPEND != 0);
        let file = told(how.mode(mode).custom_flags(flags_here(flags)).open(path(p)))?;
        Ok(self.has(There::File(Arc::new(file))))
    }

    fn close(&mut self, n: Number) {
        self.all.remove(&n);
    }

    fn read(&mut self, file: Number, most: usize, at: Option<u64>) -> Result<Vec<u8>, Error> {
        let mut f = self.file(file)?;
        let mut bytes = vec![0; most];
        // As the JDK does it: a signal that came meanwhile is no error of the file's.
        let n = told(again(|| match at {
            Some(at) => f.read_at(&mut bytes, at),
            None => f.read(&mut bytes),
        }))?;
        bytes.truncate(n);
        Ok(bytes)
    }

    fn write(&mut self, file: Number, bytes: &[u8], at: Option<u64>) -> Result<usize, Error> {
        let mut f = self.file(file)?;
        told(again(|| match at {
            Some(at) => f.write_at(bytes, at),
            None => f.write(bytes),
        }))
    }

    fn seek(&mut self, file: Number, to: i64, from: u32) -> Result<u64, Error> {
        let to = match from {
            0 => SeekFrom::Start(u64::try_from(to).map_err(|_| "EINVAL")?),
            1 => SeekFrom::Current(to),
            _ => SeekFrom::End(to),
        };
        let mut f = self.file(file)?;
        told(f.seek(to))
    }

    fn resize(&mut self, file: Number, size: u64) -> Result<(), Error> {
        told(self.file(file)?.set_len(size))
    }

    fn sync(&mut self, file: Number, contents_only: bool) -> Result<(), Error> {
        let f = self.file(file)?;
        told(if contents_only { f.sync_data() } else { f.sync_all() })
    }

    fn locks(&mut self, file: Number, from: u64, count: u64, shared: Option<bool>) -> Result<bool, Error> {
        match fcntl(self.file(file)?, FcntlArg::F_SETLK(&part(from, count, shared))) {
            Ok(_) => Ok(true),
            Err(Errno::EAGAIN | Errno::EACCES) => Ok(false),
            Err(e) => Err(name_of(&e.into())),
        }
    }

    fn waits_to_lock(&mut self, file: Number, from: u64, count: u64, shared: bool) -> Number {
        let n = self.number();
        // Not a second descriptor: when one is closed, the process loses all locks that it has on the file.
        let f = match self.all.get(&file) {
            Some(There::File(f)) => Some(f.clone()),
            _ => None,
        };
        self.asks(move || {
            let done = match f {
                Some(f) => loop {
                    match fcntl(&*f, FcntlArg::F_SETLKW(&part(from, count, Some(shared)))) {
                        Err(Errno::EINTR) => {}
                        done => break done.map(|_| ()).map_err(|e| Failed(name_of(&e.into()))),
                    }
                },
                None => Err(Failed("EBADF")),
            };
            Event::Locked(n, done)
        });
        n
    }

    fn stat(&mut self, of: FileTarget) -> Result<Stat, Error> {
        let m = match of {
            FileTarget::Path(p) => fs::metadata(path(p)),
            FileTarget::Itself(p) => fs::symlink_metadata(path(p)),
            FileTarget::Open(n) => self.file(n)?.metadata(),
        };
        told(m).map(|m| stat_of(&m))
    }

    fn set_mode(&mut self, of: FileTarget, mode: u32) -> Result<(), Error> {
        let mode = Permissions::from_mode(mode & 0o7777);
        told(match of {
            FileTarget::Path(p) => fs::set_permissions(path(p), mode),
            FileTarget::Itself(_) => return Err("EOPNOTSUPP"),
            FileTarget::Open(n) => self.file(n)?.set_permissions(mode),
        })
    }

    fn set_owner(&mut self, of: FileTarget, user: Option<u32>, group: Option<u32>) -> Result<(), Error> {
        told(match of {
            FileTarget::Path(p) => unix::fs::chown(path(p), user, group),
            FileTarget::Itself(p) => unix::fs::lchown(path(p), user, group),
            FileTarget::Open(n) => unix::fs::fchown(self.file(n)?, user, group),
        })
    }

    fn set_time(&mut self, of: FileTarget, at: i64) -> Result<(), Error> {
        told(match of {
            // By its name, without opening it: whoever has a file may set its times, read it or not; a pipe isn't waited
            // for; and a file that is opened and closed loses the locks that this process has on it.
            FileTarget::Path(p) => {
                let (keeps, sets) = (
                    TimeSpec::UTIME_OMIT,
                    TimeSpec::new(at.div_euclid(1_000_000_000) as _, at.rem_euclid(1_000_000_000) as _),
                );
                utimensat(AT_FDCWD, path(p), &keeps, &sets, UtimensatFlags::FollowSymlink).map_err(io::Error::from)
            }
            FileTarget::Itself(_) => return Err("EOPNOTSUPP"),
            FileTarget::Open(n) => self.file(n)?.set_times(time(at)),
        })
    }

    fn list(&mut self, p: &[u8]) -> Result<Vec<String>, Error> {
        let all = told(fs::read_dir(path(p)))?;
        told(all.map(|e| Ok(e?.file_name().to_string_lossy().into_owned())).collect())
    }

    fn does(&mut self, p: &[u8], what: &DirOp) -> Result<(), Error> {
        let p = path(p);
        told(match what {
            DirOp::MakeDirectory(mode) => fs::DirBuilder::new().mode(*mode).create(p),
            DirOp::Remove { directory: true } => fs::remove_dir(p),
            DirOp::Remove { directory: false } => fs::remove_file(p),
            DirOp::Rename(to) => fs::rename(p, path(to)),
            DirOp::Link(to) => fs::hard_link(p, path(to)),
            DirOp::MakeLink(to) => std::os::unix::fs::symlink(path(to), p),
        })
    }

    fn watches(&mut self, p: &[u8]) -> Result<Number, Error> {
        let n = self.number();
        let seen = told(seen_in(path(p)))?;
        let ends = watches(n, path(p).into(), seen, self.tells.clone());
        self.all.insert(n, There::Watched { _ends: ends });
        Ok(n)
    }

    fn link_to(&mut self, p: &[u8]) -> Result<Vec<u8>, Error> {
        told(fs::read_link(path(p))).map(|p| p.as_os_str().as_bytes().to_vec())
    }

    fn real(&mut self, p: &[u8]) -> Result<Vec<u8>, Error> {
        told(fs::canonicalize(path(p))).map(|p| p.as_os_str().as_bytes().to_vec())
    }

    /// The system's own answer, as the JDK asks for it: with its lists of who may do what, and for whoever runs this.
    fn may(&mut self, p: &[u8], what: u32) -> Result<(), Error> {
        let what = AccessFlags::from_bits_truncate(what as i32);
        told(access(path(p), what).map_err(io::Error::from))
    }

    fn space(&mut self, p: &[u8]) -> Result<(u64, u64), Error> {
        let there = told(statvfs(path(p)).map_err(io::Error::from))?;
        let bytes = |blocks: u64| blocks.saturating_mul(there.fragment_size() as u64);
        Ok((bytes(there.blocks_available() as u64), bytes(there.blocks() as u64)))
    }

    fn prints(&mut self, errors: bool, bytes: &[u8]) -> Result<(), Error> {
        told(if errors {
            io::stderr().lock().write_all(bytes)
        } else {
            let mut out = io::stdout().lock();
            out.write_all(bytes).and_then(|()| out.flush())
        })
    }

    fn listens_to_input(&mut self) -> Number {
        let n = self.number();
        let goes_on = Some(reads(n, io::stdin(), self.tells.clone()));
        self.all.insert(n, There::Stream { own: None, goes_on, out: None });
        n
    }

    fn goes_on(&mut self, n: Number) {
        if let Some(There::Stream { goes_on: Some(go_on), .. }) = self.all.get(&n) {
            _ = go_on.send(());
        }
    }

    fn sends(&mut self, n: Number, bytes: Vec<u8>) {
        if let Some(There::Stream { out: Some(out), .. }) = self.all.get(&n) {
            _ = out.send(bytes);
        }
    }

    fn ends(&mut self, n: Number) {
        if let Some(There::Stream { out, .. }) = self.all.get_mut(&n) {
            *out = None;
        }
    }

    fn binds(&mut self, at: Address) -> Result<(Number, Address), Error> {
        // Bound and no more: nobody from outside is let in before the program listens. With `SO_REUSEADDR`, as the JDK
        // sets it for a server's socket on these systems.
        let real = real(at);
        let family = if real.is_ipv4() { AddressFamily::Inet } else { AddressFamily::Inet6 };
        // Closed in a program that this one starts: by a call of its own, since macOS has no flag for it at the making.
        let made = socket(family, SockType::Stream, SockFlag::empty(), None).and_then(|own| {
            fcntl(&own, FcntlArg::F_SETFD(FdFlag::FD_CLOEXEC))?;
            setsockopt(&own, sockopt::ReuseAddr, &true)?;
            bind(own.as_raw_fd(), &SockaddrStorage::from(real))?;
            Ok(own)
        });
        // Only a name for the socket: it doesn't listen yet.
        let own = TcpListener::from(told(made.map_err(io::Error::from))?);
        let at = from_socket_addr(told(own.local_addr())?);
        Ok((self.has(There::Bound(own)), at))
    }

    fn listens(&mut self, n: Number) {
        let Some(There::Bound(own)) = self.all.get(&n) else { return };
        let (Ok(own), Ok(at)) = (own.try_clone(), own.local_addr()) else { return };
        // As many wait as the system lets: the program's own number is the emulated side's matter.
        if listen(&own, Backlog::MAXCONN).is_err() {
            return;
        }
        let over = Arc::new(AtomicBool::new(false));
        let (is_over, tells, comes, next) = (over.clone(), self.tells.clone(), self.comes.clone(), self.next.clone());
        let thread = std::thread::spawn(move || loop {
            let came = own.accept();
            if is_over.load(Ordering::SeqCst) {
                return;
            }
            let Ok((stream, from)) = came else {
                // Such as that there are too many files: those who wait stay.
                std::thread::sleep(LOOKS);
                if is_over.load(Ordering::SeqCst) {
                    return;
                }
                continue;
            };
            let Ok(local) = stream.local_addr() else { continue };
            let new = next.fetch_add(1, Ordering::Relaxed);
            _ = comes.send((new, stream));
            _ = tells.send(Event::Accepted(n, new, from_socket_addr(local), from_socket_addr(from)));
        });
        self.all.insert(n, There::Listener(Waiter { over, thread: Some(thread) }, at));
    }

    fn connects(&mut self, to: Address) -> Number {
        let n = self.number();
        let comes = self.comes.clone();
        self.asks(move || {
            let made = TcpStream::connect(real(to)).and_then(|own| {
                let at = (from_socket_addr(own.local_addr()?), from_socket_addr(own.peer_addr()?));
                _ = comes.send((n, own));
                Ok(at)
            });
            Event::Connected(n, told(made).map_err(Failed))
        });
        n
    }

    fn has_datagrams(&mut self, at: Address) -> Result<(Number, Address), Error> {
        let own = told(UdpSocket::bind(real(at)))?;
        let at = from_socket_addr(told(own.local_addr())?);
        let reads = told(own.try_clone())?;
        // In case that the word to wake it is lost.
        told(own.set_read_timeout(Some(Duration::from_secs(1))))?;
        let (n, tells) = (self.number(), self.tells.clone());
        let over = Arc::new(AtomicBool::new(false));
        let is_over = over.clone();
        let thread = std::thread::spawn(move || {
            let mut bytes = vec![0; PIECE];
            while !is_over.load(Ordering::SeqCst) {
                let Ok((count, from)) = reads.recv_from(&mut bytes) else { continue };
                if !is_over.load(Ordering::SeqCst) {
                    _ = tells.send(Event::Datagram(n, from_socket_addr(from), bytes[..count].to_vec()));
                }
            }
        });
        self.all.insert(n, There::Datagrams(Waiter { over, thread: Some(thread) }, own));
        Ok((n, at))
    }

    fn sends_datagram(&mut self, n: Number, to: Address, bytes: &[u8], goes: Goes) -> Result<(), Error> {
        let Some(There::Datagrams(_, own)) = self.all.get(&n) else { return Err("EBADF") };
        if goes.to_all {
            told(own.set_broadcast(true))?;
        }
        if let Some(hops) = goes.hops {
            told(own.set_multicast_ttl_v4(hops))?;
        }
        if let Some(to_ours) = goes.to_ours {
            told(own.set_multicast_loop_v4(to_ours))?;
        }
        let mut to = real(to);
        if let (Ok(SocketAddr::V6(_)), IpAddr::V4(ip)) = (own.local_addr(), to.ip()) {
            to.set_ip(ip.to_ipv6_mapped().into());
        }
        told(own.send_to(bytes, to)).map(|_| ())
    }

    fn joins(&mut self, n: Number, group: u32, by: u32, joins: bool) -> Result<(), Error> {
        let Some(There::Datagrams(_, own)) = self.all.get(&n) else { return Err("EBADF") };
        let (group, by) = (group.into(), by.into());
        told(if joins { own.join_multicast_v4(&group, &by) } else { own.leave_multicast_v4(&group, &by) })
    }

    fn looks_up(&mut self, name: &str) -> Number {
        let (n, name) = (self.number(), name.to_string());
        self.asks(move || {
            let all = (name.as_str(), 0).to_socket_addrs().into_iter().flatten();
            let mut four: Vec<u32> = vec![];
            for a in all {
                if let SocketAddr::V4(a) = a {
                    let ip = u32::from(*a.ip());
                    if !four.contains(&ip) {
                        four.push(ip);
                    }
                }
            }
            Event::Known(n, four)
        });
        n
    }

    fn names(&mut self, ip: u32) -> Number {
        let n = self.number();
        self.asks(move || {
            let ip = Ipv4Addr::from(ip).to_string();
            let name = if cfg!(target_os = "macos") {
                let says = says("dscacheutil", &["-q", "host", "-a", "ip_address", &ip]).unwrap_or_default();
                says.lines().find_map(|l| l.strip_prefix("name: ").map(String::from))
            } else {
                says("getent", &["hosts", &ip]).and_then(|s| s.split_whitespace().nth(1).map(String::from))
            };
            Event::Named(n, name)
        });
        n
    }

    fn starts(&mut self, c: &Command) -> Result<Child, Error> {
        let os = |b: &[u8]| OsStr::from_bytes(b).to_owned();
        let mut command = std::process::Command::new(path(&c.path));
        command.arg0(os(&c.words[0])).args(c.words[1..].iter().map(|w| os(w)));
        command.current_dir(path(&c.directory)).env_clear();
        for e in &c.environment {
            // Windows has names that begin so, and here it is no name.
            if let Some(at) = e.iter().position(|b| *b == b'=').filter(|at| *at > 0) {
                command.env(os(&e[..at]), os(&e[at + 1..]));
            }
        }
        let (mut pipes, mut output) = ([None; 3], None::<PipeWriter>);
        let (mut input, mut outputs) = (None, vec![]);
        for (i, has) in c.has.iter().enumerate() {
            let has: Stdio = match has {
                ChildStdio::Nothing => Stdio::null(),
                ChildStdio::Ours(0) => Stdio::inherit(),
                ChildStdio::Ours(1) => io::stdout().into(),
                ChildStdio::Ours(_) => io::stderr().into(),
                ChildStdio::File(n) => told(self.file(*n)?.try_clone())?.into(),
                ChildStdio::Same => match &output {
                    Some(o) => told(o.try_clone())?.into(),
                    None => return Err("EBADF"),
                },
                ChildStdio::Pipe => {
                    let (reads, writes) = told(io::pipe())?;
                    pipes[i] = Some(self.number());
                    if i == 0 {
                        input = Some(writes);
                        reads.into()
                    } else {
                        outputs.push((i, reads));
                        if i == 1 {
                            output = Some(told(writes.try_clone())?);
                        }
                        writes.into()
                    }
                }
            };
            match i {
                0 => command.stdin(has),
                1 => command.stdout(has),
                _ => command.stderr(has),
            };
        }
        let mut child = told(command.spawn())?;
        // Else its output would never end.
        drop((command, output));
        let stream = |goes_on, out| There::Stream { own: None, goes_on, out };
        if let (Some(n), Some(to)) = (pipes[0], input) {
            self.all.insert(n, stream(None, Some(writes(n, to, self.tells.clone(), drop))));
        }
        for (i, from) in outputs {
            let n = pipes[i].expect("it is one");
            self.all.insert(n, stream(Some(reads(n, from, self.tells.clone())), None));
        }
        let (number, process) = (self.number(), child.id() as i64);
        self.asks(move || {
            let status = child.wait().map_or(1, |s| s.code().unwrap_or_else(|| 128 + s.signal().unwrap_or(0)));
            Event::Exited(number, status)
        });
        Ok(Child { number, process, pipes })
    }

    fn signals(&mut self, process: i64, signal: i32) -> Result<(), Error> {
        let signal = if signal == 0 { None } else { Some(Signal::try_from(signal).map_err(|_| "EINVAL")?) };
        let process = i32::try_from(process).map_err(|_| "ESRCH")?;
        told(kill(Pid::from_raw(process), signal).map_err(io::Error::from))
    }

    fn waits(&mut self, most: Duration) {
        if self.early.is_none() {
            self.early = self.events.recv_timeout(most).ok();
        }
    }

    fn comes(&mut self) -> Option<Event> {
        let e = self.early.take().or_else(|| self.events.try_recv().ok())?;
        self.untold.extend(self.came.try_iter());
        let (Event::Accepted(_, n, ..) | Event::Connected(n, _)) = e else { return Some(e) };
        if let Some(own) = self.untold.remove(&n) {
            match carries(n, own, &self.tells) {
                Ok(there) => _ = self.all.insert(n, there),
                Err(e) => _ = self.tells.send(Event::End(n, Some(Failed(name_of(&e))))),
            }
        }
        Some(e)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn seen(file: u64, size: u64, written: i64, changed: i64, is_directory: bool) -> Seen {
        Seen { file, size, written: (written, 0), changed: (changed, 0), is_directory }
    }

    #[test]
    fn what_happened_between_two_looks_into_a_directory() {
        let look =
            |all: &[(&str, Seen)]| all.iter().map(|(n, s)| (n.to_string(), s.clone())).collect::<BTreeMap<_, _>>();
        let before = look(&[
            ("longer", seen(1, 5, 1, 1, false)),
            ("mode", seen(2, 5, 1, 1, false)),
            ("gone", seen(3, 5, 1, 1, false)),
            ("another", seen(4, 5, 1, 1, false)),
            ("filled", seen(5, 9, 1, 1, true)),
            ("folder's mode", seen(6, 9, 1, 1, true)),
            ("same", seen(7, 5, 1, 1, false)),
        ]);
        let after = look(&[
            ("longer", seen(1, 6, 7, 7, false)),
            ("mode", seen(2, 5, 1, 3, false)),
            ("another", seen(8, 5, 5, 5, false)),
            ("filled", seen(5, 9, 6, 6, true)),
            ("folder's mode", seen(6, 9, 1, 4, true)),
            ("same", seen(7, 5, 1, 1, false)),
            ("moved here", seen(9, 5, 1, 2, false)),
            ("empty", seen(10, 0, 8, 8, false)),
        ]);
        let expected = [
            ("another", happens::REMOVED),
            ("gone", happens::REMOVED),
            ("moved here", happens::MADE),
            ("mode", happens::ABOUT),
            ("folder's mode", happens::ABOUT | happens::IS_DIRECTORY),
            ("another", happens::MADE),
            ("another", happens::WRITTEN),
            ("longer", happens::WRITTEN),
            ("empty", happens::MADE),
        ];
        assert_eq!(between(&before, &after), expected.map(|(n, w)| (n.to_string(), w)));
        assert_eq!(between(&after, &after), []);
    }

    /// An event of another, or None if none comes soon.
    fn next(here: &mut Here) -> Option<Event> {
        here.waits(Duration::from_millis(300));
        here.comes()
    }

    /// What a new connection has to say comes after the connection: whoever asks knows no such number before.
    #[test]
    fn nothing_is_read_from_a_connection_before_it_is_told() {
        let mut here = Here::default();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let mut there = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        there.write_all(b"hello").unwrap();
        // The thread that accepts it has come as far as this when another event is taken.
        here.comes.send((7, listener.accept().unwrap().0)).unwrap();
        here.tells.send(Event::Wrote(1, 1)).unwrap();
        assert_eq!(next(&mut here), Some(Event::Wrote(1, 1)));
        assert_eq!(next(&mut here), None);
        here.tells.send(Event::Accepted(2, 7, Address::default(), Address::default())).unwrap();
        assert!(matches!(next(&mut here), Some(Event::Accepted(..))));
        assert_eq!(next(&mut here), Some(Event::Bytes(7, b"hello".into())));
    }

    /// Linux has locks of an open file, which count as another program's.
    #[cfg(target_os = "linux")]
    #[test]
    fn locks_are_the_computers() {
        let at = std::env::temp_dir().join(format!("determino-locks-{}", std::process::id()));
        fs::write(&at, b"0123456789").unwrap();
        let other = File::open(&at).unwrap();
        let locks = |shared| fcntl(&other, FcntlArg::F_OFD_SETLK(&part(2, 3, shared)));
        let mut here = Here::default();
        let n = here.open(at.as_os_str().as_bytes(), flags::READ_AND_WRITE, 0).unwrap();
        locks(Some(true)).unwrap();
        assert_eq!(here.locks(n, 4, 1, Some(false)), Ok(false));
        assert_eq!(here.locks(n, 4, 1, Some(true)), Ok(true));
        assert_eq!(here.locks(n, 5, i64::MAX as u64, Some(false)), Ok(true));
        let waits = here.waits_to_lock(n, 0, 0, false);
        assert_eq!(next(&mut here), None);
        locks(None).unwrap();
        assert_eq!(next(&mut here), Some(Event::Locked(waits, Ok(()))));
        assert_eq!(locks(Some(true)), Err(Errno::EAGAIN));
        here.locks(n, 0, 0, None).unwrap();
        locks(Some(true)).unwrap();
        fs::remove_file(at).unwrap();
    }

    /// Closing any descriptor of a file gives up the process's locks on it, so the file isn't opened for this.
    #[cfg(target_os = "linux")]
    #[test]
    fn setting_a_files_time_by_its_name_keeps_the_locks_on_it() {
        let at = std::env::temp_dir().join(format!("determino-time-{}", std::process::id()));
        fs::write(&at, b"0123456789").unwrap();
        let other = File::open(&at).unwrap();
        let locks = || fcntl(&other, FcntlArg::F_OFD_SETLK(&part(0, 0, Some(true))));
        let mut here = Here::default();
        let n = here.open(at.as_os_str().as_bytes(), flags::READ_AND_WRITE, 0).unwrap();
        assert_eq!(here.locks(n, 0, 0, Some(false)), Ok(true));
        assert_eq!(here.set_time(FileTarget::Path(at.as_os_str().as_bytes()), 5_000_000_007), Ok(()));
        assert_eq!(locks(), Err(Errno::EAGAIN));
        let m = fs::metadata(&at).unwrap();
        assert_eq!((m.mtime(), m.mtime_nsec()), (5, 7));
        assert_eq!(here.set_time(FileTarget::Path(b"/nowhere/at/all"), 0), Err("ENOENT"));
        fs::remove_file(at).unwrap();
    }

    /// As on a real system: who connects to a port that is only bound is refused.
    #[test]
    fn a_bound_socket_lets_nobody_in_before_it_listens() {
        let mut here = Here::default();
        let (n, at) = here.binds(Address { ip: Ip::Four(127 << 24 | 1), port: 0 }).unwrap();
        let comes = || TcpStream::connect(real(at)).map(|_| ()).map_err(|e| e.kind());
        assert_eq!(comes(), Err(ErrorKind::ConnectionRefused));
        here.listens(n);
        assert_eq!(comes(), Ok(()));
        assert!(matches!(next(&mut here), Some(Event::Accepted(..))));
        here.close(n);
    }

    /// Without a program that is asked and whose lines are taken apart.
    #[test]
    fn the_space_and_the_rights_of_a_file_are_the_systems_own() {
        let mut here = Here::default();
        let at = std::env::temp_dir().join(format!("determino space {}", std::process::id()));
        fs::write(&at, b"").unwrap();
        let (free, all) = here.space(at.as_os_str().as_bytes()).unwrap();
        assert!(0 < free && free <= all, "{free} of {all}");
        assert_eq!(here.may(at.as_os_str().as_bytes(), 6), Ok(()));
        // Nobody can run it, whoever they are.
        assert_eq!(here.may(at.as_os_str().as_bytes(), 1), Err("EACCES"));
        fs::remove_file(&at).unwrap();
        assert_eq!(here.space(at.as_os_str().as_bytes()), Err("ENOENT"));
        assert_eq!(here.may(at.as_os_str().as_bytes(), 4), Err("ENOENT"));
    }

    /// A wake-up that fails, as a connection to a listener does while no file can be opened, is tried again; before, the
    /// close waited for ever for the thread.
    #[test]
    fn a_waiting_thread_is_woken_again_until_it_ends() {
        let (over, woken) = (Arc::new(AtomicBool::new(false)), Arc::new(AtomicU32::new(0)));
        let (is_over, sees) = (over.clone(), woken.clone());
        // It goes on as if only the third wake-up had reached it.
        let thread = std::thread::spawn(move || {
            while !(is_over.load(Ordering::SeqCst) && sees.load(Ordering::SeqCst) >= 3) {
                std::thread::sleep(Duration::from_millis(1));
            }
        });
        let mut waiter = Waiter { over, thread: Some(thread) };
        waiter.ends(|| _ = woken.fetch_add(1, Ordering::SeqCst));
        assert!(waiter.thread.is_none());
        assert_eq!(woken.load(Ordering::SeqCst), 3);
    }

    #[test]
    fn a_signal_to_a_process_tells_why_it_failed() {
        let mut here = Here::default();
        assert_eq!(here.signals(std::process::id() as i64, 0), Ok(()));
        assert_eq!(here.signals(std::process::id() as i64, 1_000), Err("EINVAL"));
        // More than any system's highest number of a process.
        assert_eq!(here.signals(i32::MAX as i64, 0), Err("ESRCH"));
    }
}
