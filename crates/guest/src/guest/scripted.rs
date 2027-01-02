//! A process without a program: whoever drives the world says what it does, one call of the kernel's at a time. What it
//! does to its machine is what any process does; only what it wants next is made up.

use crate::guest::calls::{events, flags, Address, Kind};
use crate::guest::{Answer, AttributeCall, Bytes, CreateKind, IoTarget, NetCall, PathCall, Request};
use determino_base::clock::Deadline;
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Scripted {
    /// What the others see as its command, and the words after it.
    pub name: String,
    pub arguments: Vec<String>,
    /// `NAME=value` each, as whoever started it gave them.
    #[serde(default)]
    pub environment: Vec<String>,
}

/// Its only thread. Between two calls it stands before nothing.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Thread {
    /// The last that it was told to do, and what came of it. None: it is still in it.
    pub call: Option<Call>,
    pub answer: Option<Answer>,
    /// Between two calls it waits for what this of its numbers, a watch, has to tell: as a server does that sleeps until
    /// one of its connections has something. None: between two calls it stands before nothing.
    pub waits: Option<u32>,
    /// The wait ends then at the latest: it wakes, and the watch has told it nothing.
    #[serde(default)]
    pub until: Option<Deadline>,
    /// What the watch told it, number and events of each. It waits again once whoever drives has taken this.
    pub woken: Option<Vec<(u32, u32)>>,
}

/// What such a process can be told to do. Numbers and flags are the kernel's: see [`Request`].
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Call {
    Open {
        path: String,
        flags: u32,
        mode: u32,
    },
    Read {
        fd: u32,
        count: u32,
        at: Option<u64>,
    },
    Write {
        fd: u32,
        bytes: Vec<u8>,
        at: Option<u64>,
    },
    Seek {
        fd: u32,
        to: i64,
        from: u32,
    },
    Resize {
        fd: u32,
        size: u64,
    },
    Size {
        fd: u32,
    },
    Sync {
        fd: u32,
        contents_only: bool,
    },
    Lock {
        fd: u32,
        from: u64,
        count: u64,
        shared: bool,
        waits: bool,
    },
    Unlock {
        fd: u32,
        from: u64,
        count: u64,
    },
    Close {
        fd: u32,
    },
    List {
        path: String,
    },
    MakeDirectory {
        path: String,
    },
    Remove {
        path: String,
        directory: bool,
    },
    Rename {
        path: String,
        to: String,
    },
    /// The names of a file's attributes.
    Attributes {
        path: String,
    },
    GetAttribute {
        path: String,
        name: String,
    },
    SetAttribute {
        path: String,
        name: String,
        value: Vec<u8>,
    },
    RemoveAttribute {
        path: String,
        name: String,
    },
    /// What the files that it makes from now on may not have in their mode.
    Umask(u32),
    /// The same by Windows's own call.
    Move {
        path: String,
        to: String,
    },
    /// A file without a name.
    MemoryFile,
    Socket,
    DatagramSocket,
    /// A datagram to an address of IPv4, whatever the socket is connected to.
    SendTo {
        fd: u32,
        to: Address,
        bytes: Vec<u8>,
    },
    /// The next datagram that has arrived, and who sent it; or what has arrived on a connection.
    ReceiveFrom {
        fd: u32,
        max: u32,
        /// It stays there for the next call.
        peeks: bool,
        /// Where it would have to wait it is an error.
        at_once: bool,
    },
    /// Something that tells which of the numbers it watches have something to read: see [`Thread::waits`].
    Watcher,
    /// From now on the watcher tells of that number, or no more.
    Watch {
        watcher: u32,
        fd: u32,
        on: bool,
    },
    Connect {
        fd: u32,
        to: Address,
    },
    Bind {
        fd: u32,
        to: Address,
    },
    Listen {
        fd: u32,
        backlog: u32,
    },
    Accept {
        fd: u32,
    },
    /// It says no more, and still hears.
    SaysAll {
        fd: u32,
    },
    Exit {
        status: i32,
    },
}

/// An answer, by what it is.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum CallResult {
    Nothing,
    Number(i64),
    Truth(bool),
    /// The number of something open.
    Open(u32),
    Bytes(Vec<u8>),
    /// A datagram and its sender.
    Datagram(Address, Vec<u8>),
    Names(Vec<String>),
    /// By the name that POSIX gives it.
    Error(String),
}

impl Call {
    /// By its name and words, as the bindings write it. Bytes are text whose characters they are; a word that isn't said is
    /// empty. Whom to connect with is an address, or nobody for the machine itself.
    pub fn parse(name: &str, words: &[&str]) -> Result<Call, String> {
        fn number<T: std::str::FromStr>(text: &str) -> Result<T, String> {
            text.parse().map_err(|_| format!("{text:?} is no number that fits there"))
        }
        let at = |text: &str| if text.is_empty() { Ok(None) } else { number(text).map(Some) };
        let yes = |text: &str| text == "true";
        Ok(match (name, words) {
            ("open", [path, how]) => Call::Open { path: path.to_string(), flags: opens(how)?, mode: 0o666 },
            ("read", [fd, count, from]) => Call::Read { fd: number(fd)?, count: number(count)?, at: at(from)? },
            ("write", [fd, bytes, to]) => Call::Write { fd: number(fd)?, bytes: bytes_of(bytes)?, at: at(to)? },
            ("seek", [fd, to]) => Call::Seek { fd: number(fd)?, to: number(to)?, from: 0 },
            ("resize", [fd, size]) => Call::Resize { fd: number(fd)?, size: number(size)? },
            ("size", [fd]) => Call::Size { fd: number(fd)? },
            ("sync", [fd, contents_only]) => Call::Sync { fd: number(fd)?, contents_only: yes(contents_only) },
            ("lock", [fd, from, count, shared, waits]) => {
                let (from, count, shared, waits) = (number(from)?, number(count)?, yes(shared), yes(waits));
                Call::Lock { fd: number(fd)?, from, count, shared, waits }
            }
            ("unlock", [fd, from, count]) => {
                Call::Unlock { fd: number(fd)?, from: number(from)?, count: number(count)? }
            }
            ("close", [fd]) => Call::Close { fd: number(fd)? },
            ("list", [path]) => Call::List { path: path.to_string() },
            ("make directory", [path]) => Call::MakeDirectory { path: path.to_string() },
            ("remove", [path]) => Call::Remove { path: path.to_string(), directory: false },
            ("remove directory", [path]) => Call::Remove { path: path.to_string(), directory: true },
            ("rename", [path, to]) => Call::Rename { path: path.to_string(), to: to.to_string() },
            ("attributes", [path]) => Call::Attributes { path: path.to_string() },
            ("get attribute", [path, name]) => Call::GetAttribute { path: path.to_string(), name: name.to_string() },
            ("set attribute", [path, name, value]) => {
                Call::SetAttribute { path: path.to_string(), name: name.to_string(), value: bytes_of(value)? }
            }
            ("remove attribute", [path, name]) => {
                Call::RemoveAttribute { path: path.to_string(), name: name.to_string() }
            }
            ("umask", [mode]) => Call::Umask(number(mode)?),
            ("memory file", []) => Call::MemoryFile,
            ("socket", []) => Call::Socket,
            ("datagram socket", []) => Call::DatagramSocket,
            ("send to", [fd, ip, port, bytes]) => {
                let ip = ip.parse::<std::net::Ipv4Addr>().map_err(|_| format!("{ip:?} is not an IPv4 address"))?;
                Call::SendTo {
                    fd: number(fd)?,
                    to: Address { ip: Ip::Four(ip.into()), port: number(port)? },
                    bytes: bytes_of(bytes)?,
                }
            }
            ("receive from", [fd, max, peeks, at_once]) => {
                let (peeks, at_once) = (yes(peeks), yes(at_once));
                Call::ReceiveFrom { fd: number(fd)?, max: number(max)?, peeks, at_once }
            }
            ("watcher", []) => Call::Watcher,
            ("watch", [watcher, fd]) => Call::Watch { watcher: number(watcher)?, fd: number(fd)?, on: true },
            ("unwatch", [watcher, fd]) => Call::Watch { watcher: number(watcher)?, fd: number(fd)?, on: false },
            ("connect", [fd, ip, port]) => {
                let ip = match ip.parse::<std::net::Ipv4Addr>() {
                    Ok(ip) => ip.into(),
                    Err(_) if ip.is_empty() => 0x7f00_0001,
                    Err(_) => number(ip)?,
                };
                Call::Connect { fd: number(fd)?, to: Address { ip: Ip::Four(ip), port: number(port)? } }
            }
            ("bind", [fd, port]) => {
                Call::Bind { fd: number(fd)?, to: Address { ip: Ip::Four(0), port: number(port)? } }
            }
            ("listen", [fd]) => Call::Listen { fd: number(fd)?, backlog: 50 },
            ("accept", [fd]) => Call::Accept { fd: number(fd)? },
            ("says all", [fd]) => Call::SaysAll { fd: number(fd)? },
            ("exit", [status]) => Call::Exit { status: number(status)? },
            _ => return Err(format!("there is no call {name:?} with {} words", words.len())),
        })
    }

    pub fn request(&self) -> Request {
        let text = |t: &str| Bytes::Own(t.as_bytes().to_vec());
        let net = |fd: &u32, call: NetCall| Request::Net { fd: *fd, call };
        let path = |path: &str, call: PathCall| Request::Path { path: text(path), call };
        let attribute = |path: &str, call| Request::Attribute { of: IoTarget::Path(text(path)), call };
        match self {
            Call::Open { path, flags, mode } => Request::Open { path: text(path), flags: *flags, mode: *mode },
            Call::Read { fd, count, at } => Request::Read { fd: *fd, max: *count, at: *at },
            Call::Write { fd, bytes, at } => Request::Write { fd: *fd, bytes: Bytes::Own(bytes.clone()), at: *at },
            Call::Seek { fd, to, from } => Request::Seek { fd: *fd, to: *to, from: *from },
            Call::Resize { fd, size } => Request::Resize { fd: *fd, size: *size },
            Call::Size { fd } => Request::Stat(IoTarget::Number(*fd)),
            Call::Sync { fd, contents_only } => Request::Sync { fd: *fd, contents_only: *contents_only, full: false },
            Call::Lock { fd, from, count, shared, waits } => {
                Request::LockPart { fd: *fd, from: *from, count: *count, shared: *shared, waits: *waits }
            }
            Call::Unlock { fd, from, count } => Request::UnlockPart { fd: *fd, from: *from, count: *count },
            Call::Close { fd } => Request::Close { fd: *fd },
            Call::List { path } => Request::List(text(path)),
            Call::MakeDirectory { path: p } => path(p, PathCall::MakeDirectory(0o777)),
            Call::Remove { path: p, directory } => path(p, PathCall::Remove { directory: *directory }),
            Call::Move { path: p, to } => path(p, PathCall::Move { to: text(to), replaces: true }),
            Call::Rename { path: p, to } => path(p, PathCall::Rename(text(to))),
            // As much as Linux lets there be of each.
            Call::Attributes { path } => attribute(path, AttributeCall::Names { most: 1 << 16 }),
            Call::GetAttribute { path, name } => {
                attribute(path, AttributeCall::Get { name: text(name), most: 1 << 16 })
            }
            Call::SetAttribute { path, name, value } => {
                let value = Bytes::Own(value.clone());
                attribute(path, AttributeCall::Set { name: text(name), value, new: None })
            }
            Call::RemoveAttribute { path, name } => attribute(path, AttributeCall::Remove { name: text(name) }),
            Call::Umask(mode) => Request::Umask(*mode),
            Call::MemoryFile => Request::Make(CreateKind::Memory),
            Call::Socket => Request::Make(CreateKind::Socket(Kind::Stream)),
            Call::DatagramSocket => Request::Make(CreateKind::Socket(Kind::Datagram)),
            Call::SendTo { fd, to, bytes } => {
                let Ip::Four(ip) = to.ip else { unreachable!("it is parsed as one of IPv4") };
                let name = [&[2, 0], &to.port.to_be_bytes()[..], &ip.to_be_bytes()[..], &[0; 8]].concat();
                net(
                    fd,
                    NetCall::Send {
                        to: Some(Bytes::Own(name)),
                        bytes: Bytes::Own(bytes.clone()),
                        at_once: false,
                        urgent: false,
                    },
                )
            }
            Call::ReceiveFrom { fd, max, peeks, at_once } => {
                net(fd, NetCall::Receive { max: *max, peeks: *peeks, at_once: *at_once, urgent: false })
            }
            Call::Watcher => Request::Make(CreateKind::Watch),
            Call::Watch { watcher, fd, on } => {
                Request::Watch { fd: *watcher, what: if *on { 1 } else { 2 }, of: *fd, events: events::IN }
            }
            Call::Connect { fd, to } => net(fd, NetCall::Connect(Some(*to))),
            Call::Bind { fd, to } => net(fd, NetCall::Bind(*to)),
            Call::Listen { fd, backlog } => net(fd, NetCall::Listen(*backlog)),
            Call::Accept { fd } => net(fd, NetCall::Accept),
            Call::SaysAll { fd } => net(fd, NetCall::Shutdown { receiving: false, sending: true }),
            Call::Exit { status } => Request::End(*status),
        }
    }
}

/// Bytes as the text whose characters they are.
fn bytes_of(text: &str) -> Result<Vec<u8>, String> {
    text.chars().map(|c| u8::try_from(c as u32).map_err(|_| format!("{c:?} is not a byte"))).collect()
}

/// What the letters mean that C and Python have for it: `r`, `w`, `a` or `x`, and a `+`.
fn opens(how: &str) -> Result<u32, String> {
    let (first, both) = how.strip_suffix('+').map_or((how, false), |h| (h, true));
    let rest = match first {
        "r" => 0,
        "w" => flags::MAKE | flags::CUT,
        "a" => flags::MAKE | flags::APPEND,
        "x" => flags::MAKE | flags::NEW,
        _ => return Err(format!("a file is opened by r, w, a or x, and maybe a +, not {how:?}")),
    };
    Ok(rest
        | if both {
            flags::READ_AND_WRITE
        } else if first == "r" {
            0
        } else {
            flags::WRITE
        })
}

impl CallResult {
    /// Its kind and itself, for the bindings.
    pub fn words(self) -> (&'static str, Vec<String>) {
        match self {
            CallResult::Nothing => ("nothing", vec![]),
            CallResult::Number(n) => ("number", vec![n.to_string()]),
            CallResult::Truth(b) => ("truth", vec![b.to_string()]),
            CallResult::Open(fd) => ("open", vec![fd.to_string()]),
            CallResult::Bytes(b) => ("bytes", vec![b.into_iter().map(char::from).collect()]),
            CallResult::Datagram(from, b) => {
                ("datagram", vec![from.ip.to_string(), from.port.to_string(), b.into_iter().map(char::from).collect()])
            }
            CallResult::Names(names) => ("names", names),
            CallResult::Error(e) => ("error", vec![e]),
        }
    }
}

impl Thread {
    /// None: it stands before nothing, until it is told to do something.
    pub fn next(&self) -> Option<Request> {
        if let Some(call) = self.call.as_ref().filter(|_| self.answer.is_none()) {
            return Some(call.request());
        }
        let watch = self.waits.filter(|_| self.woken.is_none())?;
        Some(Request::Watched { fd: watch, most: 64, until: self.until })
    }

    /// It was told to do something and that isn't done.
    pub fn is_in_call(&self) -> bool {
        self.call.is_some() && self.answer.is_none()
    }

    /// The kernel's answer to what it stood before: to its call, or else to its wait.
    pub fn done(&mut self, answer: Answer) {
        if self.is_in_call() {
            self.answer = Some(answer);
            return;
        }
        self.until = None;
        self.woken = Some(match answer {
            Answer::Words(w) => w.chunks_exact(2).map(|c| (c[0] as u32, c[1] as u32)).collect(),
            // The watch is no more: it doesn't wait for it again.
            _ => {
                self.waits = None;
                vec![]
            }
        });
    }

    /// What came of the last call. None: it was told nothing yet, or is still in it.
    pub fn result(&self) -> Option<CallResult> {
        let (call, answer) = (self.call.as_ref()?, self.answer.as_ref()?);
        Some(match (call, answer) {
            // Who doesn't wait for a lock that another has.
            (Call::Lock { waits: false, .. }, Answer::Error(e)) if e == "EAGAIN" => CallResult::Truth(false),
            (_, Answer::Error(e)) => CallResult::Error(e.clone()),
            (Call::Lock { .. }, a) => CallResult::Truth(*a == Answer::Word(1)),
            (
                Call::Open { .. } | Call::MemoryFile | Call::Socket | Call::DatagramSocket | Call::Watcher,
                Answer::Word(n),
            ) => CallResult::Open(*n as u32),
            (Call::Accept { .. }, Answer::Words(w)) => CallResult::Open(w[0] as u32),
            (Call::Connect { fd, .. }, _) => CallResult::Open(*fd),
            (Call::Size { .. }, Answer::About(a)) => CallResult::Number(a.words[3]),
            (Call::Write { .. } | Call::SendTo { .. } | Call::Seek { .. } | Call::Umask(_), Answer::Word(n)) => {
                CallResult::Number(*n)
            }
            (_, Answer::From(from, _, b)) => CallResult::Datagram(*from, b.clone()),
            // Each name ends in a nought.
            (Call::Attributes { .. }, Answer::Bytes(b)) => {
                let names = b.split_inclusive(|b| *b == 0).map(|n| String::from_utf8_lossy(&n[..n.len() - 1]).into());
                CallResult::Names(names.collect())
            }
            (_, Answer::Bytes(b)) => CallResult::Bytes(b.clone()),
            (_, Answer::Names(names, _)) => CallResult::Names(names.clone()),
            _ => CallResult::Nothing,
        })
    }

    pub fn format_state(&self) -> String {
        let call = match (&self.call, &self.answer) {
            (None, _) => "  has done nothing yet\n".into(),
            (Some(c), None) => format!("  is in {}\n", brief(&format!("{c:?}"))),
            (Some(c), Some(a)) => format!("  did {}: {}\n", brief(&format!("{c:?}")), brief(&format!("{a:?}"))),
        };
        match (self.waits, &self.woken) {
            (None, None) => call,
            (Some(watch), None) => format!("{call}  waits for what {watch} watches\n"),
            (_, Some(woken)) => format!("{call}  was woken for {woken:?}\n"),
        }
    }
}

/// A text with each long list of numbers, such as the bytes of a write, as how many they are.
fn brief(text: &str) -> String {
    let mut out = String::new();
    let mut rest = text;
    while let Some(at) = rest.find('[') {
        let list = &rest[at + 1..];
        let end = list.find(|c: char| !c.is_ascii_digit() && !", ".contains(c)).unwrap_or(list.len());
        let count = list[..end].split(',').count();
        out += &rest[..at];
        if list[end..].starts_with(']') && count > 32 {
            out += &format!("[{count} bytes]");
            rest = &list[end + 1..];
        } else {
            out.push('[');
            rest = list;
        }
    }
    out + rest
}

#[test]
fn a_long_write_is_shown_by_its_length() {
    let call = Call::Write { fd: 4, bytes: vec![7; 200_000], at: None };
    let thread = Thread { call: Some(call), ..Thread::default() };
    assert_eq!(thread.format_state(), "  is in Write { fd: 4, bytes: [200000 bytes], at: None }\n");
    assert_eq!(brief("Write { bytes: [1, 2] } [x]"), "Write { bytes: [1, 2] } [x]");
}
