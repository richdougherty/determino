//! A machine's file system, and the disk under it. A name in a directory leads to a file by its number (its inode);
//! a file lives for as long as it has a name or somebody has it open.
//!
//! What programs see is `nodes`: a call does all of it in one step. What outlasts the power is another matter:
//!
//! - a disk that is **sure**: everything, at once;
//! - **ext4** in its default mode, on Linux: contents wait in memory as pages, and changes of names and sizes in a
//!   journal. A page goes to the disk when it likes, the journal's changes one after the other. A page that had no
//!   place on the disk is first given one, which is when the file's new size goes into the journal; until the page
//!   has arrived and the journal says so, its place reads as noughts. So after a failure a file can have its new size
//!   and nothing in it;
//! - **btrfs**: see `disk/btrfs.rs`.
//!
//! The rules were read from Linux 6.12 and
//! seen on 6.18. Simple: one user owns all, there is room unless a script says how much (`disk/room.rs`), a page goes to the disk whole unless a script [tears](Disk::tear) it, and times aren't journalled by themselves.

pub mod apfs;
pub mod attributes;
pub mod btrfs;
pub mod letters;
pub mod room;
pub mod streams;

use crate::disk::apfs::Apfs;
use crate::disk::attributes::Attributes;
use crate::disk::btrfs::Btrfs;
use crate::disk::room::Room;
use crate::guest::Answer;
use crate::jvm::image::Image;
use crate::jvm::mixed;
use crate::os::system::System;
use crate::os::windows;
use crate::shared::Shared;
use serde::{Deserialize, Serialize};
use std::borrow::Cow;
use std::collections::{BTreeMap, BTreeSet, HashSet, VecDeque};

/// A file's number.
pub type Node = u32;
pub const ROOT: Node = 1;

/// What a file's mode can hold: POSIX's nine bits, and what Windows keeps.
const MODE: u32 = 0o777 | 0x27 << 16;

/// The bits above them, which are nobody's to change: a socket, or a link, whose contents are the path that it leads to.
const KIND: u32 = 0o170000;
const LINK: u32 = 0o120000;
/// Linux goes through so many of them for one path.
const MOST_LINKS: usize = 40;

/// The name POSIX gives an error.
pub type Error = &'static str;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct File {
    pub what: What,
    /// How many names lead to it.
    pub names: u32,
    /// Who may: the nine bits of POSIX's. On Windows also what else it keeps, above them.
    pub mode: u32,
    /// When it was last changed, in nanoseconds since 1970.
    pub changed: i64,
    pub attributes: Attributes,
    /// Other contents, by names: see [`streams`].
    pub streams: BTreeMap<String, Node>,
}

impl File {
    pub fn is_link(&self) -> bool {
        self.mode & KIND == LINK
    }
}

/// Files by their paths; a directory has no contents, and a link has the path that it leads to.
pub type Contents = BTreeMap<String, Option<Vec<u8>>>;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum What {
    File(Shared<Vec<u8>>),
    Directory(BTreeMap<String, Node>),
}

/// What a path leads to.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Place {
    Node(Node),
    /// A class file of the JDK's, or a directory above one.
    Jdk(String),
    /// On no disk: the kernel's own.
    Device(Device),
}

/// The files under `/dev` that every program may use, and that folder. Simple: `/` doesn't list it, and nothing else is in it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Device {
    Folder,
    Null,
    Zero,
    /// Noughts, and no room for what is written.
    Full,
    Random,
    Urandom,
}

const DEVICES: [(&str, Device); 5] = [
    ("full", Device::Full),
    ("null", Device::Null),
    ("random", Device::Random),
    ("urandom", Device::Urandom),
    ("zero", Device::Zero),
];

/// The longest file that is modelled, and what the run stops with at a longer one.
const MOST_BYTES: u64 = 16 << 30;
pub(crate) const TOO_LONG: Error = "a file of more than 16 GiB";

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Disk {
    /// By which names are compared.
    pub system: System,
    pub nodes: Shared<BTreeMap<Node, File>>,
    /// On Linux the names in a directory come in an order that follows from this; 0: sorted.
    pub salt: u64,
    next: Node,
    /// The JDK's class files, under `/jdk/`. Nothing writes there.
    pub jdk: Option<Image>,
    /// None of the three: the disk is sure.
    pub ext4: Option<Ext4>,
    pub btrfs: Option<Btrfs>,
    pub apfs: Option<Apfs>,
    /// None: always enough.
    pub room: Option<Room>,
    /// Pages that the drive won't write the next time that it gets them.
    refuses: BTreeSet<(Node, u32)>,
    /// Files of which it has refused one.
    refused: BTreeMap<Node, Refused>,
}

/// What APFS sorts a directory's names by: 22 bits of a CRC-32C over the letters of the folded name, four bytes each.
fn apfs_order(name: &str) -> u32 {
    let bytes = letters::folded(name).chars().flat_map(|c| (c as u32).to_le_bytes()).collect::<Vec<_>>();
    let one = |sum: u32, _| sum >> 1 ^ if sum & 1 == 1 { 0x82f6_3b78 } else { 0 };
    bytes.iter().fold(!0, |sum, b| (0..8).fold(sum ^ *b as u32, one)) & 0x3f_ffff
}

/// What Linux keeps to tell of it: how often it happened, and whether anybody has been told of the last time.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Refused {
    times: u32,
    told: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Ext4 {
    /// Bytes in a page, and in a block of the disk.
    pub page: usize,
    /// What the kernel knows of each file, beside what programs see.
    kept: Shared<BTreeMap<Node, Kept>>,
    /// What isn't safe yet, the oldest first.
    journal: Vec<Entry>,
    /// Contents that arrived, in places of which the journal doesn't say yet that there is anything in them.
    arrived: BTreeMap<u32, (Node, u32, Vec<u8>)>,
    count: u32,
    /// What is safe.
    files: Shared<BTreeMap<Node, Safe>>,
    blocks: BTreeMap<Node, Shared<BTreeMap<u32, Vec<u8>>>>,
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Kept {
    /// The size that the journal has been told.
    size: usize,
    /// Pages that have a place with something in it.
    placed: BTreeSet<u32>,
    /// Those whose first contents the drive refused. The kernel takes the place for one with something in it, and writes
    /// there, but it still reads as noughts once the page is no longer in memory, until the file is cut before it.
    lost: BTreeSet<u32>,
    pages: BTreeMap<u32, Page>,
    /// It was cut to nothing: who closes it last sends its pages off.
    cut: bool,
}

/// A page that isn't on the disk as it is in memory.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Page {
    /// It has no place yet.
    Delayed,
    /// It has one, new, and is on its way.
    Sent,
    /// Its place is one with something in it.
    Written,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Entry {
    of: Node,
    change: Change,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Change {
    /// A new file under a name. If it is a link its contents are there with it.
    New {
        directory: bool,
        size: usize,
        name: (Node, String),
        mode: u32,
        changed: i64,
    },
    /// Names go and come, at once; to nothing, or to a file.
    Names(Vec<(Node, String, Option<Node>)>),
    Size {
        size: usize,
        changed: i64,
    },
    /// The end of its last page is noughts on the disk before this.
    Cut {
        size: usize,
        changed: i64,
    },
    Mode(u32),
    Attributes(Attributes),
    /// There is something in this place now: what arrived under this number.
    Placed(u32, u32),
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Safe {
    /// A directory's names.
    names: Option<BTreeMap<String, Node>>,
    streams: BTreeMap<String, Node>,
    size: usize,
    mode: u32,
    changed: i64,
    attributes: Attributes,
}

/// What a drive writes whole or not at all.
const SECTOR: usize = 512;

/// Something that the disk or the kernel does by itself.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum Own {
    /// The file's pages that have no place get one, and are sent.
    Send(Node),
    /// A page arrives; on macOS's APFS at the drive, and isn't safe yet.
    Page(Node, u32),
    /// The journal's oldest change is safe; on btrfs all changes are, with the contents that have arrived; on APFS the
    /// drive is given all changes.
    Commit,
    /// A drive writes one of the things that it was given, on APFS.
    Written(u32),
}

pub fn plain(path: &str) -> String {
    let mut out: Vec<&str> = Vec::new();
    for name in path.split('/').filter(|n| !n.is_empty() && *n != ".") {
        if name == ".." {
            out.pop();
        } else {
            out.push(name);
        }
    }
    format!("/{}", out.join("/"))
}

/// Every name in the directories, from the root on.
fn paths(nodes: &BTreeMap<Node, File>) -> Vec<(String, Node)> {
    let mut out = Vec::new();
    let mut to_do = vec![(String::new(), ROOT)];
    while let Some((path, n)) = to_do.pop() {
        out.push((if path.is_empty() { "/".into() } else { path.clone() }, n));
        if let What::Directory(d) = &nodes[&n].what {
            to_do.extend(d.iter().rev().map(|(name, n)| (format!("{path}/{name}"), *n)));
        }
    }
    out
}

impl Default for Disk {
    fn default() -> Disk {
        let root = File {
            what: What::Directory(BTreeMap::new()),
            names: 1,
            mode: 0o755,
            changed: 0,
            attributes: vec![],
            streams: BTreeMap::new(),
        };
        let mut d = Disk {
            system: System::Linux,
            nodes: BTreeMap::from([(ROOT, root)]).into(),
            salt: 0,
            next: ROOT + 1,
            jdk: None,
            ext4: None,
            btrfs: None,
            apfs: None,
            room: None,
            refuses: BTreeSet::new(),
            refused: BTreeMap::new(),
        };
        d.make((ROOT, "tmp"), true, 0o777, 0);
        d
    }
}

impl Disk {
    /// What a program's path is on the disk.
    pub(crate) fn here(&self, path: &str) -> Result<String, Error> {
        if self.system == System::Linux && path.len() >= self.system.longest_path() {
            return Err("ENAMETOOLONG");
        }
        if self.system.is_windows() {
            windows::inside(path)
        } else {
            Ok(path.into())
        }
    }

    /// What a path is for a program.
    pub(crate) fn there(&self, path: &str) -> String {
        if self.system.is_windows() {
            windows::outside(path)
        } else {
            path.into()
        }
    }

    /// As Windows gives it: what is there with the names that it has, and what isn't as it was said.
    fn real_or_not(&self, path: &str) -> String {
        let (mut there, mut rest) = (plain(path), String::new());
        loop {
            if let Ok(real) = self.real(&there) {
                return format!("{}{rest}", if real == "/" { "" } else { &real });
            }
            let Some((above, name)) = there.rsplit_once('/') else { return rest };
            rest = format!("/{name}{rest}");
            there = if above.is_empty() { "/".into() } else { above.into() };
        }
    }

    /// The same for POSIX, without links. One that leads nowhere stays.
    fn without_links_or_not(&self, path: &str) -> String {
        if self.next_link(path, true).is_none() {
            return plain(path);
        }
        let (mut there, mut rest) = (path.trim_end_matches('/'), String::new());
        while let Some((above, name)) = there.rsplit_once('/') {
            if let Ok(real) = self.real(there) {
                return plain(&format!("{real}{rest}"));
            }
            (there, rest) = (above, format!("/{name}{rest}"));
        }
        plain(path)
    }

    /// What the kernel answers of a path that is only asked about: what is there (stat), or its name without links, which
    /// has to be there or not.
    pub(crate) fn asked(&self, path: &str, real: Option<bool>) -> Result<Answer, Error> {
        let path = &self.here(path)?;
        match real {
            Some(false) if self.system.is_windows() => {
                let real = self.real_or_not(path);
                Ok(Answer::Bytes(self.there(if real.is_empty() { "/" } else { &real }).into_bytes()))
            }
            Some(true) if self.system.is_windows() => Ok(Answer::Bytes(self.there(&self.real(path)?).into_bytes())),
            None => match self.find(path)? {
                Place::Device(_) if self.system.is_windows() => Err("EINVAL"),
                place => Ok(self.stat(&place)),
            },
            Some(must) => match self.real(path) {
                Err(e) if must => Err(e),
                Err(_) => Ok(Answer::Bytes(self.without_links_or_not(path).into_bytes())),
                Ok(path) => Ok(Answer::Bytes(path.into_bytes())),
            },
        }
    }

    pub(crate) fn stat(&self, place: &Place) -> Answer {
        let what = |directory| if directory { 0o040000 } else { 0o100000 };
        Answer::Words(match place {
            Place::Node(n) => {
                let f = &self.nodes[n];
                let (directory, size) = match &f.what {
                    What::File(b) => (false, b.len()),
                    What::Directory(_) if self.system.is_windows() => (true, 0),
                    What::Directory(names) if self.system.is_mac() => (true, 32 * (names.len() + 2)),
                    What::Directory(_) => (true, 4096),
                };
                vec![(what(directory) | f.mode) as i64, *n as i64, f.names as i64, size as i64, f.changed]
            }
            Place::Device(Device::Folder) => vec![0o040755, 0, 1, 4096, 0],
            Place::Device(_) => vec![0o020666, 0, 1, 0, 0],
            place => match self.bytes(place) {
                Ok(b) => vec![what(false) as i64 | 0o444, 0, 1, b.len() as i64, 0],
                Err(_) => vec![what(true) as i64 | 0o555, 0, 1, 4096, 0],
            },
        })
    }

    // Paths.

    pub fn directory(&self, n: Node) -> Option<&BTreeMap<String, Node>> {
        match &self.nodes.get(&n)?.what {
            What::Directory(d) => Some(d),
            What::File(_) => None,
        }
    }

    /// What a directory has under a name: the name as it has it, and the file. On macOS another name can be the same one,
    /// in large letters or with its accents apart.
    fn entry<'a>(&'a self, d: Node, name: &'a str) -> Option<(&'a str, Node)> {
        if let Some((file, stream)) = self.stream(name) {
            let n = self.entry(d, file)?.1;
            return if stream.is_empty() { Some((file, n)) } else { Some((name, self.stream_of(n, stream)?)) };
        }
        let names = self.directory(d)?;
        let exact = names.get_key_value(name);
        let same = |folds: fn(&str) -> String| {
            let folded = folds(name);
            names.iter().find(|n| folds(n.0) == folded)
        };
        let found = match self.system {
            System::Linux => exact,
            System::Mac => exact.or_else(|| same(letters::folded)),
            System::Windows => exact.or_else(|| same(letters::large)),
        };
        found.map(|(name, n)| (&name[..], *n))
    }

    pub fn has(&self, d: Node, name: &str) -> bool {
        self.entry(d, name).is_some()
    }

    /// Is that file there under this name still? Or that stream of it.
    pub fn leads(&self, d: Node, name: &str, to: Node) -> bool {
        self.entry(d, name).is_some_and(|e| e.1 == to)
    }

    /// The name that the directory has for this one, or this one.
    pub fn as_kept(&self, d: Node, name: &str) -> String {
        self.entry(d, name).map_or(name, |e| e.0).into()
    }

    /// What is in it, if it is a directory.
    pub fn names(&self, p: &Place) -> Option<Vec<String>> {
        match p {
            Place::Node(n) => Some(self.directory(*n)?.keys().cloned().collect()),
            Place::Jdk(name) => self.jdk.as_ref()?.names(name),
            Place::Device(Device::Folder) => Some(DEVICES.iter().map(|d| d.0.into()).collect()),
            Place::Device(_) => None,
        }
    }

    /// The same in the order in which the system lists them. NTFS sorts them, large letters and small alike. APFS goes by
    /// a sum over each name. On Linux it depends: ext4 mixes a random number of the disk's into such a sum.
    pub fn listed(&self, p: &Place) -> Option<Vec<String>> {
        let mut names = self.names(p)?;
        match self.system {
            System::Windows => names.sort_by_cached_key(|n| letters::large(n)),
            System::Mac => names.sort_by_cached_key(|n| (apfs_order(n), n.clone())),
            System::Linux if self.salt == 0 => {}
            System::Linux => {
                let sum = |n: &str| n.bytes().fold(self.salt, |sum, b| mixed(sum, b as u64));
                names.sort_by_cached_key(|n| (sum(n), n.clone()));
            }
        }
        Some(names)
    }

    /// The directory that a path's last name is in, and that name; none if it ends in `/`, `.` or `..`. Simple: from
    /// the root, also when it doesn't begin with `/`; and all in one look.
    fn walk<'a>(&self, path: &'a str) -> Result<(Vec<Node>, Option<&'a str>), Error> {
        let mut above = vec![ROOT];
        let mut names = path.split('/').filter(|n| !n.is_empty() && *n != ".").peekable();
        if path.is_empty() {
            return Err("ENOENT");
        }
        let is_mac = self.system.is_mac();
        if is_mac && path.len() >= self.system.longest_path() {
            return Err("ENAMETOOLONG");
        }
        while let Some(name) = names.next() {
            let d = above[above.len() - 1];
            self.directory(d).ok_or("ENOTDIR")?;
            if !self.is_way(d) {
                return Err("EACCES");
            }
            let length = match self.system {
                System::Linux => name.len(),
                System::Mac | System::Windows => name.encode_utf16().count(),
            };
            if length > 255 {
                return Err("ENAMETOOLONG");
            } else if name == ".." {
                if above.len() > 1 {
                    above.pop();
                }
            } else if names.peek().is_none() {
                return Ok((above, Some(name)));
            } else {
                // Windows says that the path is wrong, not the file.
                let none = if self.system.is_windows() { "ENOTDIR" } else { "ENOENT" };
                above.push(self.entry(d, name).ok_or(none)?.1);
            }
        }
        Ok((above, None))
    }

    /// Whether the mode of this directory lets a path go through it.
    fn is_way(&self, d: Node) -> bool {
        self.system.is_windows() || self.nodes[&d].mode & 0o100 > 0
    }

    pub fn is_link(&self, n: Node) -> bool {
        self.nodes.get(&n).is_some_and(File::is_link)
    }

    /// The path with what the first link in it leads to in that one's place; none if there is no link in it. `last`: also if
    /// it is the last name.
    fn next_link(&self, path: &str, last: bool) -> Option<String> {
        let (mut above, mut from) = (vec![ROOT], 0);
        for name in path.split('/') {
            let to = from + name.len();
            match name {
                "" | "." => {}
                ".." if above.len() > 1 => _ = above.pop(),
                ".." => {}
                _ => {
                    let d = above[above.len() - 1];
                    let n = self.entry(d, name).filter(|_| self.is_way(d))?.1;
                    if self.is_link(n) && (last || to < path.len()) {
                        let What::File(there) = &self.nodes[&n].what else { return None };
                        let there = String::from_utf8_lossy(there);
                        let before = if there.starts_with('/') { "" } else { &path[..from] };
                        return Some(format!("{before}{there}{}", &path[to..]));
                    }
                    above.push(n);
                }
            }
            from = to + 1;
        }
        None
    }

    /// The path without the links in it. `last`: also if it is the last name; one with a `/` behind it always is followed.
    pub fn without_links<'a>(&self, path: &'a str, last: bool) -> Result<Cow<'a, str>, Error> {
        let mut path = Cow::Borrowed(path);
        for _ in 0..=MOST_LINKS {
            match self.next_link(&path, last) {
                Some(next) => path = Cow::Owned(next),
                None => return Ok(path),
            }
        }
        Err("ELOOP")
    }

    /// The directory and the name in it, for who makes a name or takes one away. What it is a link to doesn't matter.
    pub fn name<'a>(&self, path: &'a str) -> Result<(Node, &'a str), Error> {
        if self.jdk.is_some() && (path == "/jdk" || path.starts_with("/jdk/")) {
            return Err("EROFS");
        }
        if let Some(Ok(d)) = self.device(path) {
            return Err(match d {
                _ if self.system.is_windows() => "EINVAL",
                Device::Folder => "EBUSY",
                _ => "EACCES",
            });
        }
        // Its last name is the same with links and without.
        let last = path.split('/').rfind(|n| !n.is_empty() && *n != ".");
        let Some(name) = last.filter(|n| *n != "..") else { return self.walk(path).and(Err("EBUSY")) };
        let whole = self.without_links(path.trim_end_matches('/'), false)?;
        let (above, _) = self.walk(&whole)?;
        Ok((above[above.len() - 1], name))
    }

    /// If the path is one of the kernel's under `/dev`: that. Whoever sets a machine up can put a folder of this name on the
    /// disk; what isn't a device is looked for there.
    fn device(&self, path: &str) -> Option<Result<Device, Error>> {
        if self.system.is_windows() {
            // It is in every directory, and none tells.
            let name = path.rsplit('/').next()?;
            return name.eq_ignore_ascii_case("nul").then_some(Ok(Device::Null));
        }
        let real = plain(path);
        let below = real.strip_prefix("/dev").filter(|_| !path.is_empty())?;
        if below.is_empty() {
            let on_disk = self.has(ROOT, "dev");
            return (!on_disk).then_some(Ok(Device::Folder));
        }
        let (name, more) = below.strip_prefix('/')?.split_once('/').map_or((&below[1..], false), |b| (b.0, true));
        let device = DEVICES.iter().find(|d| d.0 == name)?.1;
        Some(if more || path.ends_with('/') { Err("ENOTDIR") } else { Ok(device) })
    }

    /// What it leads to, through links.
    pub fn find(&self, path: &str) -> Result<Place, Error> {
        self.place(&self.without_links(path, true)?)
    }

    /// The same, but if the last name is a link's: the link.
    pub fn itself(&self, path: &str) -> Result<Place, Error> {
        self.place(&self.without_links(path, false)?)
    }

    /// There is no link in the path, but perhaps at its end.
    fn place(&self, path: &str) -> Result<Place, Error> {
        if let Some(jdk) = self.jdk.as_ref().filter(|_| path == "/jdk" || path.starts_with("/jdk/")) {
            let path = plain(path);
            let Some(below) = path.strip_prefix("/jdk") else { return self.place(&path) };
            let below = below.trim_matches('/');
            return if jdk.file(below).is_some() || jdk.package(below) {
                Ok(Place::Jdk(below.into()))
            } else {
                Err("ENOENT")
            };
        }
        if let Some(d) = self.device(path) {
            return d.map(Place::Device);
        }
        let (above, name) = self.walk(path)?;
        let d = above[above.len() - 1];
        let Some(name) = name else { return Ok(Place::Node(d)) };
        self.directory(d).ok_or("ENOTDIR")?;
        let n = self.entry(d, name).ok_or("ENOENT")?.1;
        if (path.ends_with('/') || path.ends_with("/.")) && self.directory(n).is_none() {
            return Err("ENOTDIR");
        }
        Ok(Place::Node(n))
    }

    /// The path without links, `.`, `..` and `/` twice, if it leads somewhere; on macOS with each name as the disk has it.
    pub fn real(&self, path: &str) -> Result<String, Error> {
        let path = self.without_links(path, true)?;
        let (place, path) = (self.place(&path)?, plain(&path));
        if self.system == System::Linux || !matches!(place, Place::Node(_)) {
            return Ok(path);
        }
        let (mut d, mut out) = (ROOT, String::new());
        for name in path.split('/').filter(|n| !n.is_empty()) {
            let (kept, n) = self.entry(d, name).ok_or("ENOENT")?;
            out += "/";
            out += kept;
            d = n;
        }
        Ok(if out.is_empty() { "/".into() } else { out })
    }

    pub fn bytes(&self, p: &Place) -> Result<&[u8], Error> {
        match p {
            Place::Node(n) => match &self.nodes[n].what {
                What::File(b) => Ok(b),
                What::Directory(_) => Err("EISDIR"),
            },
            Place::Jdk(name) => {
                let class = self.jdk.as_ref().and_then(|j| j.file(name));
                class.ok_or("EISDIR")
            }
            Place::Device(Device::Folder) => Err("EISDIR"),
            Place::Device(_) => Ok(&[]),
        }
    }

    /// The directory of this path, with those above, made if it wasn't there.
    pub fn folder(&mut self, path: &str) -> Result<Node, Error> {
        let path = self.without_links(path, true)?.into_owned();
        let mut d = ROOT;
        for n in path.split('/').filter(|n| !n.is_empty()) {
            self.directory(d).ok_or("ENOTDIR")?;
            let there = self.entry(d, n).map(|e| e.1);
            d = there.unwrap_or_else(|| self.make((d, n), true, 0o755, 0));
        }
        Ok(d)
    }

    /// On a Mac `/tmp`, `/var` and `/etc` are links into `/private`. What is there already goes along.
    pub(crate) fn links_to_private(&mut self) {
        for name in ["tmp", "var", "etc"] {
            let d = self.folder("/private").expect("nothing else has that name");
            let is_there = self.has(ROOT, name) && self.rename((ROOT, name), (d, name), 0).is_ok();
            if !is_there {
                self.make((d, name), true, 0o755, 0);
            }
            self.make_link((ROOT, name), &format!("private/{name}"), 0);
        }
    }

    /// Whoever sets a machine up puts files there, with the directories above. They are safe.
    pub fn put(&mut self, path: &str, bytes: Vec<u8>) -> Result<(), Error> {
        let path = &self.without_links(path, true)?.into_owned();
        let (above, last) = path.trim_end_matches('/').rsplit_once('/').unwrap_or(("", path));
        if last.is_empty() {
            return Err("EISDIR");
        }
        let d = self.folder(above)?;
        self.directory(d).ok_or("ENOTDIR")?;
        let there = self.entry(d, last).map(|e| e.1);
        let f = there.unwrap_or_else(|| self.make((d, last), false, 0o644, 0));
        self.write(f, 0, &bytes, 0);
        self.settle();
        Ok(())
    }

    /// The same of a directory.
    pub fn put_directory(&mut self, path: &str) -> Result<(), Error> {
        let d = self.folder(path)?;
        self.directory(d).ok_or("ENOTDIR")?;
        self.settle();
        Ok(())
    }

    /// What is in a directory is gone, and these files are there instead, all safe: a power failure may have left them. By
    /// their paths; none is a directory.
    pub fn replace(&mut self, directory: &str, files: BTreeMap<String, Option<Vec<u8>>>) -> Result<(), Error> {
        let within = format!("{}/", self.without_links(directory, true)?.trim_end_matches('/'));
        let mut gone: Vec<_> = paths(&self.nodes).into_iter().filter(|(path, _)| path.starts_with(&within)).collect();
        // What is in a directory goes before the directory.
        gone.sort_by_key(|(path, _)| std::cmp::Reverse(path.len()));
        for (path, n) in gone {
            let (above, name) = path.rsplit_once('/').expect("it begins with one");
            let above = self.folder(above)?;
            self.unlink((above, name), self.directory(n).is_some(), 0)?;
        }
        self.settle();
        for (path, bytes) in files {
            match bytes {
                Some(bytes) => self.put(&path, bytes)?,
                None => self.put_directory(&path)?,
            }
        }
        Ok(())
    }

    /// A path that leads to it.
    pub fn named(&self, n: Node) -> Option<String> {
        let f = self.nodes.get(&n)?;
        self.all().into_iter().find(|a| std::ptr::eq(a.2, f)).map(|a| a.0)
    }

    /// Every file by its path, with its number, for who looks at it.
    pub fn all(&self) -> Vec<(String, Node, &File)> {
        paths(&self.nodes).into_iter().map(|(path, n)| (path, n, &self.nodes[&n])).collect()
    }

    // Changes. Each says whether it may, first; and then does all of it.

    fn journal(&mut self, of: Node, mut change: Change) {
        if let Change::Names(names) = &mut change {
            for (d, name, _) in names {
                let stream = self.stream(name).and_then(|(file, of)| Some((self.entry(*d, file)?.1, of.to_string())));
                if let Some(stream) = stream {
                    (*d, *name) = stream;
                }
            }
        }
        if let Some(e) = &mut self.ext4 {
            e.journal.push(Entry { of, change });
        }
        if let Some(a) = &mut self.apfs {
            a.changed();
        }
    }

    fn point(&mut self, d: Node, name: &str, to: Option<Node>, now: i64) {
        if let Some((file, stream)) = self.stream(name) {
            let n = self.entry(d, file).map(|e| e.1);
            if let Some(n) = n {
                self.point_stream(n, stream, to);
            }
            return;
        }
        if let Some(d) = self.nodes.get_mut(&d) {
            d.changed = now;
            if let What::Directory(names) = &mut d.what {
                match to {
                    Some(n) => names.insert(name.into(), n),
                    None => names.remove(name),
                };
            }
        }
    }

    /// The name isn't there.
    pub fn make(&mut self, (d, name): (Node, &str), directory: bool, mode: u32, now: i64) -> Node {
        if let Some((file, stream)) = self.stream(name) {
            let n = self.entry(d, file).map(|e| e.1);
            let n = n.unwrap_or_else(|| self.make((d, file), false, mode, now));
            if stream.is_empty() {
                return n;
            }
            return self.new_stream(n, stream, mode, now);
        }
        let n = self.next;
        self.next += 1;
        let what = if directory { What::Directory(BTreeMap::new()) } else { What::File(Shared::default()) };
        self.nodes.insert(n, File { what, names: 1, mode, changed: now, attributes: vec![], streams: BTreeMap::new() });
        if let (true, Some(r)) = (directory, &mut self.room) {
            r.new_directory();
        }
        self.point(d, name, Some(n), now);
        self.journal(n, Change::New { directory, size: 0, name: (d, name.into()), mode, changed: now });
        if let Some(b) = &mut self.btrfs {
            b.created(d, n, directory);
        }
        n
    }

    /// A file without a name in a directory, that hangs from another by this one.
    fn new_stream(&mut self, of: Node, name: &str, mode: u32, now: i64) -> Node {
        let n = self.next;
        self.next += 1;
        let what = What::File(Shared::default());
        self.nodes.insert(n, File { what, names: 1, mode, changed: now, attributes: vec![], streams: BTreeMap::new() });
        self.point_stream(of, name, Some(n));
        self.journal(n, Change::New { directory: false, size: 0, name: (of, name.into()), mode, changed: now });
        n
    }

    /// A link to a path, whether something is there or not. It is safe with the path in it: ext4 has that in the inode, or
    /// in a block that goes through the journal; the others beside the file's other properties.
    pub fn make_link(&mut self, at: (Node, &str), to: &str, now: i64) {
        // macOS takes the bits from it that it takes from every new file.
        let mode = if self.system.is_mac() { 0o755 } else { 0o777 };
        let n = self.make(at, false, LINK | mode, now);
        self.nodes.get_mut(&n).expect("made").what = What::File(to.as_bytes().to_vec().into());
        if let Some(e) = &mut self.ext4 {
            e.has_with_it(n, to.as_bytes());
        }
        if let Some(b) = &mut self.btrfs {
            b.has_with_it(n, to.as_bytes());
        }
        if let Some(a) = &mut self.apfs {
            a.has_with_it(n, to.as_bytes());
        }
    }

    /// macOS's `clonefile`: a new file with the contents of that one, whose pages both have from now on, and its mode and
    /// time; the JDK sets neither afterwards.
    pub fn copy(&mut self, n: Node, to: (Node, &str), now: i64) {
        let File { what: What::File(bytes), mode, changed, attributes, .. } = &self.nodes[&n] else { return };
        let (bytes, mode, changed, attributes) = (bytes.clone(), *mode, *changed, attributes.clone());
        let new = self.make(to, false, mode, now);
        self.has_attributes(new, attributes);
        let apfs = self.apfs.take();
        self.write(new, 0, &bytes, now);
        self.apfs = apfs;
        self.nodes.get_mut(&new).expect("made").changed = changed;
        if let Some(a) = &mut self.apfs {
            a.copied(n, new);
        }
    }

    /// Bytes past the end leave noughts before them.
    /// Whether a file can have so many bytes. Simple: holes take memory here like all else, so there is an end to that.
    pub(crate) fn allows(&self, size: u64) -> Result<(), Error> {
        if i64::try_from(size).is_err() {
            Err("EINVAL")
        } else if size > self.longest() {
            Err("EFBIG")
        } else if size > MOST_BYTES {
            Err(TOO_LONG)
        } else {
            Ok(())
        }
    }

    /// The longest file that the file system has: ext4's 2^32 blocks but one.
    pub(crate) fn longest(&self) -> u64 {
        let is_ext4 = self.system == System::Linux && self.btrfs.is_none();
        if is_ext4 {
            u32::MAX as u64 * 4096
        } else {
            i64::MAX as u64
        }
    }

    pub fn write(&mut self, n: Node, at: usize, bytes: &[u8], now: i64) {
        let Some(File { what: What::File(b), changed, .. }) = self.nodes.get_mut(&n) else { return };
        if bytes.is_empty() {
            return;
        }
        let (was, end) = (b.len(), at + bytes.len());
        b.resize(was.max(end), 0);
        b[at..end].copy_from_slice(bytes);
        *changed = now;
        if let Some(r) = &mut self.room {
            r.written(n, was, at, end);
        }
        if let Some(b) = &mut self.btrfs {
            b.written(n, was, at, end);
        }
        if let Some(a) = &mut self.apfs {
            a.written(n, at, end);
        }
        let Some(e) = &mut self.ext4 else { return };
        let k = e.kept.entry(n).or_default();
        for p in at / e.page..=(end - 1) / e.page {
            if !k.placed.contains(&(p as u32)) {
                k.pages.insert(p as u32, Page::Delayed);
                continue;
            }
            k.pages.insert(p as u32, Page::Written);
            // The kernel does a page at a time: the size may end with any.
            let size = end.min((p + 1) * e.page);
            if size > k.size.max(was) {
                k.size = size;
                e.journal.push(Entry { of: n, change: Change::Size { size, changed: now } });
            }
        }
    }

    /// Shorter, or longer with noughts.
    pub fn resize(&mut self, n: Node, size: usize, now: i64) {
        let Some(File { what: What::File(b), changed, .. }) = self.nodes.get_mut(&n) else { return };
        let was = b.len();
        b.resize(size, 0);
        *changed = now;
        if let Some(r) = &mut self.room {
            r.resized(n, was, size);
        }
        if let Some(b) = &mut self.btrfs {
            b.resized(&self.nodes, n, was, size);
        }
        if let Some(a) = &mut self.apfs {
            a.resized(n, was, size);
        }
        let Some(e) = &mut self.ext4 else { return };
        let k = e.kept.entry(n).or_default();
        if size < was {
            // Pages past the end go; of the last one that has a place the end is cleared, there too.
            let keep = size.div_ceil(e.page) as u32;
            k.pages.retain(|p, _| *p < keep);
            k.placed.retain(|p| *p < keep);
            k.lost.retain(|p| *p < keep);
            k.cut |= size == 0;
            if !size.is_multiple_of(e.page) && k.placed.contains(&(keep - 1)) {
                k.pages.insert(keep - 1, Page::Written);
            }
        }
        if size != was {
            k.size = size;
            let change =
                if size < was { Change::Cut { size, changed: now } } else { Change::Size { size, changed: now } };
            e.journal.push(Entry { of: n, change });
        }
    }

    /// Who may do what, and what Windows keeps besides: see `windows::attributes`.
    pub fn set_mode(&mut self, n: Node, mode: u32) {
        let f = self.nodes.get_mut(&n).expect("it is there");
        f.mode = f.mode & KIND | mode & MODE;
        let mode = f.mode;
        self.journal(n, Change::Mode(mode));
        if let Some(b) = &mut self.btrfs {
            b.mode_changed(n);
        }
    }

    pub fn unlink(&mut self, (d, name): (Node, &str), directory: bool, now: i64) -> Result<Node, Error> {
        self.directory(d).ok_or("ENOTDIR")?;
        let n = self.entry(d, name).ok_or("ENOENT")?.1;
        let name = &self.as_kept(d, name)[..];
        match self.directory(n) {
            Some(_) if !directory => return Err("EISDIR"),
            Some(names) if !names.is_empty() => return Err("ENOTEMPTY"),
            None if directory => return Err("ENOTDIR"),
            _ => {}
        }
        self.point(d, name, None, now);
        self.nodes.get_mut(&n).expect("it has a name").names -= 1;
        self.journal(n, Change::Names(vec![(d, name.into(), None)]));
        if let Some(b) = &mut self.btrfs {
            b.unlinked((d, name), n);
        }
        Ok(n)
    }

    pub fn link(&mut self, n: Node, (d, name): (Node, &str), now: i64) -> Result<(), Error> {
        if self.directory(n).is_some() {
            return Err("EPERM");
        }
        self.directory(d).ok_or("ENOTDIR")?;
        if self.has(d, name) {
            return Err("EEXIST");
        }
        self.point(d, name, Some(n), now);
        self.nodes.get_mut(&n).expect("it has a name").names += 1;
        self.journal(n, Change::Names(vec![(d, name.into(), Some(n))]));
        if let Some(b) = &mut self.btrfs {
            b.linked(&self.nodes, d, n);
        }
        Ok(())
    }

    /// Gives what was under the new name before.
    pub fn rename(&mut self, from: (Node, &str), to: (Node, &str), now: i64) -> Result<Option<Node>, Error> {
        self.directory(from.0).ok_or("ENOTDIR")?;
        self.directory(to.0).ok_or("ENOTDIR")?;
        let n = self.entry(from.0, from.1).ok_or("ENOENT")?.1;
        let from = (from.0, &self.as_kept(from.0, from.1)[..]);
        let taken = (to.0, &self.as_kept(to.0, to.1)[..]);
        let mut old = self.entry(to.0, to.1).map(|e| e.1);
        if old == Some(n) {
            // Its own name, written in another way.
            if from != taken || to == taken {
                return Ok(None);
            }
            old = None;
        }
        let mut below = vec![n];
        while let Some(d) = below.pop() {
            if d == to.0 {
                return Err("EINVAL");
            }
            below.extend(self.directory(d).into_iter().flat_map(|d| d.values()));
        }
        if let Some(old) = old {
            match (self.directory(n), self.directory(old)) {
                (None, Some(_)) => return Err("EISDIR"),
                (Some(_), None) => return Err("ENOTDIR"),
                (Some(_), Some(names)) if !names.is_empty() => return Err("ENOTEMPTY"),
                _ => {}
            }
            self.nodes.get_mut(&old).expect("it has a name").names -= 1;
            // ext4 sends the contents that take the place of others, and doesn't wait for them.
            self.own(Own::Send(n));
        }
        self.point(from.0, from.1, None, now);
        if taken != to {
            self.point(taken.0, taken.1, None, now);
        }
        self.point(to.0, to.1, Some(n), now);
        let names = vec![(from.0, from.1.into(), None), (to.0, to.1.into(), Some(n))];
        self.journal(n, Change::Names(names));
        if let Some(b) = &mut self.btrfs {
            b.renamed(&self.nodes, from, to, n, old);
        }
        Ok(old)
    }

    /// The last who had it open for writing has closed it.
    pub fn closed(&mut self, n: Node) {
        if self.ext4.as_mut().and_then(|e| e.kept.get_mut(&n)).is_some_and(|k| std::mem::take(&mut k.cut)) {
            self.own(Own::Send(n));
        }
    }

    /// Nobody has it open: it goes, if it has no name either.
    pub fn let_go(&mut self, n: Node) {
        if self.nodes.get(&n).is_some_and(|f| f.names == 0) {
            let file = self.nodes.remove(&n).expect("it is there");
            self.refused.remove(&n);
            self.refuses.retain(|r| r.0 != n);
            if let Some(r) = &mut self.room {
                r.gone(n, &file);
            }
            if let Some(e) = &mut self.ext4 {
                e.kept.remove(&n);
            }
            if let Some(b) = &mut self.btrfs {
                b.gone(n);
            }
            if let Some(a) = &mut self.apfs {
                a.gone(n);
            }
            for s in file.streams.into_values() {
                if let Some(f) = self.nodes.get_mut(&s) {
                    f.names = 0;
                }
                self.let_go(s);
            }
        }
    }

    // The way to the disk.

    /// From here on as ext4 does; what there is now is safe.
    pub fn with_ext4(&mut self, page: usize) {
        self.ext4 = Some(Ext4 {
            page,
            kept: Shared::default(),
            journal: Vec::new(),
            arrived: BTreeMap::new(),
            count: 0,
            files: Shared::default(),
            blocks: BTreeMap::new(),
        });
        self.settle();
    }

    /// From here on as btrfs does; what there is now is safe.
    pub fn with_btrfs(&mut self, page: usize) {
        self.btrfs = Some(Btrfs::new(page, &self.nodes));
    }

    /// From here on as macOS's APFS does, on a drive that has a memory; what there is now is safe.
    pub fn with_apfs(&mut self, page: usize) {
        self.apfs = Some(Apfs::new(page, &self.nodes));
    }

    /// All that there is is safe, as if for a long time nothing had been done.
    pub fn settle(&mut self) {
        if let Some(b) = &mut self.btrfs {
            *b = Btrfs::new(b.page, &self.nodes);
        }
        if let Some(a) = &mut self.apfs {
            *a = Apfs::new(a.page, &self.nodes);
        }
        let Some(e) = &mut self.ext4 else { return };
        (e.kept, e.journal, e.arrived) = Default::default();
        (e.files, e.blocks) = Default::default();
        for (n, f) in &self.nodes {
            let (names, size) = match &f.what {
                What::Directory(d) => (Some(d.clone()), 0),
                What::File(b) => {
                    let pages = b.chunks(e.page).enumerate().map(|(p, b)| (p as u32, b.to_vec()));
                    e.blocks.insert(*n, pages.collect::<BTreeMap<_, _>>().into());
                    let placed = (0..b.len().div_ceil(e.page) as u32).collect();
                    e.kept.insert(*n, Kept { size: b.len(), placed, ..Kept::default() });
                    (None, b.len())
                }
            };
            e.files.insert(
                *n,
                Safe {
                    names,
                    streams: f.streams.clone(),
                    size,
                    mode: f.mode,
                    changed: f.changed,
                    attributes: f.attributes.clone(),
                },
            );
        }
    }

    /// What can happen by itself now.
    pub fn can(&self) -> Vec<Own> {
        if let Some(b) = &self.btrfs {
            let commit = b.can_commit().then_some(Own::Commit);
            return b.pages().map(|(n, p)| Own::Page(n, p)).chain(commit).collect();
        }
        if let Some(a) = &self.apfs {
            let commit = a.can_commit().then_some(Own::Commit);
            return a.pages().map(|(n, p)| Own::Page(n, p)).chain(commit).chain(a.given().map(Own::Written)).collect();
        }
        let Some(e) = &self.ext4 else { return Vec::new() };
        let mut out = Vec::new();
        for (n, k) in &e.kept {
            if k.pages.values().any(|p| *p == Page::Delayed) {
                out.push(Own::Send(*n));
            }
            out.extend(k.pages.iter().filter(|p| *p.1 != Page::Delayed).map(|(p, _)| Own::Page(*n, *p)));
        }
        if !e.journal.is_empty() {
            out.push(Own::Commit);
        }
        out
    }

    /// Bytes in a page.
    pub fn page(&self) -> u64 {
        let of = [
            self.ext4.as_ref().map(|e| e.page),
            self.btrfs.as_ref().map(|b| b.page),
            self.apfs.as_ref().map(|a| a.page),
        ];
        of.into_iter().flatten().next().unwrap_or(4096) as u64
    }

    /// Does it; false if it can't happen now.
    pub fn own(&mut self, what: Own) -> bool {
        if let Some(b) = &mut self.btrfs {
            return match what {
                Own::Send(_) | Own::Written(_) => false,
                Own::Page(n, p) => b.arrives(&self.nodes, n, p),
                Own::Commit => {
                    let can = b.can_commit();
                    b.commit(&self.nodes);
                    can
                }
            };
        }
        if let Some(a) = &mut self.apfs {
            return match what {
                Own::Send(_) => false,
                Own::Page(n, p) => a.hands(&self.nodes, n, p),
                Own::Commit => a.commit(&self.nodes),
                Own::Written(number) => a.writes(number),
            };
        }
        let Some(e) = &mut self.ext4 else { return false };
        match what {
            Own::Written(_) => return false,
            Own::Send(n) => return self.send(n, 0..=u32::MAX),
            Own::Page(n, p) => {
                let (Some(k), Some(f)) = (e.kept.get_mut(&n), self.nodes.get(&n)) else { return false };
                let What::File(b) = &f.what else { return false };
                let at = p as usize * e.page;
                let bytes = b[at.min(b.len())..(at + e.page).min(b.len())].to_vec();
                match k.pages.get(&p) {
                    // The kernel doesn't try again, and keeps what programs see.
                    Some(state) if *state != Page::Delayed && self.refuses.remove(&(n, p)) => {
                        if *state == Page::Sent {
                            k.placed.insert(p);
                            k.lost.insert(p);
                        }
                        let r = self.refused.entry(n).or_default();
                        if r.told || r.times == 0 {
                            *r = Refused { times: r.times + 1, told: false };
                        }
                    }
                    Some(Page::Sent) => {
                        e.count += 1;
                        e.arrived.insert(e.count, (n, p, bytes));
                        e.journal.push(Entry { of: n, change: Change::Placed(p, e.count) });
                        k.placed.insert(p);
                    }
                    Some(Page::Written) if k.lost.contains(&p) => {}
                    Some(Page::Written) => {
                        // Its place is the last that it was given, whether the journal says so yet or not.
                        match e.arrived.values_mut().rev().find(|a| (a.0, a.1) == (n, p)) {
                            Some(a) => a.2 = bytes,
                            None => drop(e.blocks.entry(n).or_default().insert(p, bytes)),
                        }
                    }
                    _ => return false,
                }
                k.pages.remove(&p);
            }
            Own::Commit => {
                let Some(first) = e.journal.first().cloned() else { return false };
                if let Change::Cut { size, .. } = first.change {
                    // Contents that go before the commit.
                    let end = (size / e.page) as u32;
                    if size % e.page > 0
                        && e.kept.get(&first.of).and_then(|k| k.pages.get(&end)) == Some(&Page::Written)
                    {
                        self.own(Own::Page(first.of, end));
                    }
                }
                let e = self.ext4.as_mut().expect("the same");
                e.journal.remove(0);
                e.commit(first);
            }
        }
        true
    }

    /// Those of its pages that have no place get one, and are on their way.
    fn send(&mut self, n: Node, pages: std::ops::RangeInclusive<u32>) -> bool {
        let Some(e) = &mut self.ext4 else { return false };
        let (Some(k), Some(f)) = (e.kept.get_mut(&n), self.nodes.get(&n)) else { return false };
        let What::File(b) = &f.what else { return false };
        let mut last = None;
        for (p, state) in k.pages.iter_mut().filter(|p| pages.contains(p.0) && *p.1 == Page::Delayed) {
            *state = Page::Sent;
            last = Some(*p as usize);
        }
        let Some(last) = last else { return false };
        let size = b.len().min((last + 1) * e.page);
        if size > k.size {
            k.size = size;
            e.journal.push(Entry { of: n, change: Change::Size { size, changed: f.changed } });
        }
        true
    }

    /// The drive has written these sectors of a page, and not the others yet: the page still waits. Only of one that is
    /// written over where it is, on ext4: a new page isn't there before all of it is, and btrfs writes elsewhere.
    pub fn tear(&mut self, n: Node, p: u32, from: u32, to: u32) -> bool {
        let (Some(e), Some(File { what: What::File(b), .. })) = (&mut self.ext4, self.nodes.get(&n)) else {
            return false;
        };
        let (from, to) = (from as usize, to as usize);
        let Some(k) = e.kept.get(&n) else { return false };
        let is_over = k.pages.get(&p) == Some(&Page::Written) && !k.lost.contains(&p);
        if !is_over || from >= to || to > e.page || from % SECTOR != 0 || to % SECTOR != 0 {
            return false;
        }
        let at = p as usize * e.page;
        // What isn't there reads as noughts.
        let mut new = b[at.min(b.len())..(at + e.page).min(b.len())].to_vec();
        new.resize(e.page, 0);
        let there = match e.arrived.values_mut().rev().find(|a| (a.0, a.1) == (n, p)) {
            Some(a) => &mut a.2,
            None => e.blocks.entry(n).or_default().entry(p).or_default(),
        };
        there.resize(e.page, 0);
        there[from..to].copy_from_slice(&new[from..to]);
        true
    }

    /// The next time that this page of a file is brought to the drive, it can't write it. Only on ext4.
    pub fn refuses(&mut self, n: Node, page: u32) -> bool {
        self.ext4.is_some() && self.nodes.contains_key(&n) && self.refuses.insert((n, page))
    }

    /// What somebody who opens the file now has been told of it: all, unless nobody has been told of the last time.
    pub fn told(&self, place: &Place) -> u32 {
        let Place::Node(n) = place else { return 0 };
        self.refused.get(n).filter(|r| r.told).map_or(0, |r| r.times)
    }

    /// Who has synced the file, and was told so much of it, is told once of a page that was refused since; without that,
    /// if nobody was.
    pub fn tells(&mut self, n: Node, told: Option<&mut u32>) -> Result<(), Error> {
        let Some(r) = self.refused.get_mut(&n) else { return Ok(()) };
        let knows = told.as_ref().map_or(r.told, |t| **t == r.times);
        if knows {
            return Ok(());
        }
        r.told = true;
        if let Some(t) = told {
            *t = r.times;
        }
        Err("EIO")
    }

    /// Until all of this file is safe; for `fdatasync` it may do less than for `fsync`.
    pub fn sync(&mut self, n: Node, contents_only: bool) {
        self.sync_pages(n, 0..=u32::MAX, contents_only);
    }

    /// macOS's `F_FULLFSYNC`: with that the drive writes all that it was given. On other disks there is nothing left to
    /// do then.
    pub fn full_sync(&mut self, n: Node) {
        self.sync(n, false);
        if let Some(a) = &mut self.apfs {
            a.commit(&self.nodes);
            a.full();
        }
    }

    /// As `msync` does it: until the pages with these bytes are safe, from here and to there, and with them the file's
    /// size.
    pub fn sync_part(&mut self, n: Node, (from, to): (u64, u64)) {
        let pages = [self.ext4.as_ref().map(|e| e.page), self.apfs.as_ref().map(|a| a.page)];
        let page = pages.into_iter().flatten().next().unwrap_or(1) as u64;
        if from < to {
            self.sync_pages(n, (from / page) as u32..=((to - 1) / page) as u32, true);
        }
    }

    /// Until these pages of it are, and what the journal has to say of the file.
    fn sync_pages(&mut self, n: Node, pages: std::ops::RangeInclusive<u32>, contents_only: bool) {
        if let Some(b) = &mut self.btrfs {
            // It never does less.
            return b.sync(&self.nodes, n);
        }
        if let Some(a) = &mut self.apfs {
            return a.fsync(&self.nodes, n, pages);
        }
        self.send(n, pages.clone());
        let among = |o: &Own| matches!(o, Own::Page(of, p) if *of == n && pages.contains(p));
        while let Some(p) = self.can().into_iter().find(among) {
            self.own(p);
        }
        // There is one journal for all: what was changed before, of any file, is safe with it.
        let counts = |e: &Entry| match e.change {
            Change::Names(_) | Change::Mode(_) | Change::Attributes(_) => !contents_only,
            _ => true,
        };
        let in_directory = |e: &Entry| match &e.change {
            Change::New { name, .. } => name.0 == n,
            Change::Names(names) => names.iter().any(|c| c.0 == n),
            _ => false,
        };
        let waits = |e: &Ext4| e.journal.iter().any(|c| (c.of == n && counts(c)) || in_directory(c));
        if self.ext4.as_ref().is_some_and(waits) {
            while self.own(Own::Commit) {}
        }
    }

    /// What can be in this directory if the power fails now: one for each way in which the disk may have done what waits, or
    /// some of it; the first is that where it did nothing. Files with their contents, and directories. None: it would
    /// have to look at more than so many states of the disk.
    pub fn after_power_cuts(&self, under: &str, most: usize) -> Option<Vec<Contents>> {
        let under = format!("{}/", under.trim_end_matches('/'));
        if let Some(a) = &self.apfs {
            return a.after_failures(&self.nodes, ROOT, most, |nodes| {
                paths(nodes).into_iter().filter(|p| p.0.starts_with(&under)).collect()
            });
        }
        let (mut out, mut known) = (Vec::new(), HashSet::new());
        let mut to_do = VecDeque::from([self.without_idle_files(&under)]);
        // No program goes on meanwhile, so the contents are the same in all of them.
        let mut seen = HashSet::from([self.waits()]);
        while let Some(d) = to_do.pop_front() {
            for what in d.can() {
                // A page that is given a place, or arrives in a new one, shows by a change at the journal's end: only when all
                // before it are safe, and it too. So one that comes while others wait leaves nothing that it wouldn't leave
                // if it came after them, and the many orders in which pages may come needn't be told apart.
                if !d.shows_without_journal(what) && d.ext4.as_ref().is_some_and(|e| !e.journal.is_empty()) {
                    continue;
                }
                let mut next = d.clone();
                if next.own(what) && seen.insert(next.waits()) {
                    to_do.push_back(next);
                }
            }
            if seen.len() > most {
                return None;
            }
            let mut left = d;
            left.power();
            let all = left.all().into_iter().filter(|f| f.0.starts_with(&under));
            let contents: Contents = all
                .map(|(path, _, f)| (path, if let What::File(b) = &f.what { Some(b.to_vec()) } else { None }))
                .collect();
            if known.insert(contents.clone()) {
                out.push(contents);
            }
        }
        Some(out)
    }

    fn shows_without_journal(&self, what: Own) -> bool {
        match (what, &self.ext4) {
            (Own::Commit, _) => true,
            (Own::Page(n, p), Some(e)) => e.kept.get(&n).and_then(|k| k.pages.get(&p)) == Some(&Page::Written),
            _ => false,
        }
    }

    /// The same disk, but files hold nothing that are neither in this directory, now or after a power cut now, nor
    /// waited for. They can be large, and who looks at many states of a disk copies it as often.
    fn without_idle_files(&self, under: &str) -> Disk {
        let mut slim = self.clone();
        slim.jdk = None;
        let mut matter: HashSet<Node> = HashSet::new();
        if let Some(e) = &self.ext4 {
            matter.extend(e.kept.iter().filter(|k| !k.1.pages.is_empty()).map(|k| *k.0));
            for c in &e.journal {
                matter.insert(c.of);
                if let Change::Names(names) = &c.change {
                    matter.extend(names.iter().filter_map(|n| n.2));
                }
            }
        }
        if let Some(b) = &self.btrfs {
            matter.extend(self.nodes.keys().filter(|n| !b.is_idle(**n)));
        }
        let mut dark = slim.clone();
        dark.power();
        for d in [&slim, &dark] {
            let inside = d.all().into_iter().map(|f| f.0).filter(|path| path.starts_with(under));
            matter.extend(inside.filter_map(|path| match d.itself(&path) {
                Ok(Place::Node(n)) => Some(n),
                _ => None,
            }));
        }
        for (n, f) in slim.nodes.iter_mut().filter(|n| !matter.contains(n.0)) {
            let What::File(bytes) = &mut f.what else { continue };
            *bytes = Shared::default();
            if let Some(e) = &mut slim.ext4 {
                e.blocks.remove(n);
                e.files.entry(*n).and_modify(|f| f.size = 0);
            }
            if let Some(b) = &mut slim.btrfs {
                b.emptied(*n);
            }
        }
        slim
    }

    /// Which pages and changes aren't safe yet: with the same contents it is the same state of the disk. On btrfs, where a
    /// commit makes safe all that has arrived, it matters which pages haven't, and whether there was a commit since.
    fn waits(&self) -> String {
        if let Some(b) = &self.btrfs {
            return format!("{:?} {}", b.pages().collect::<Vec<_>>(), b.can_commit());
        }
        let pages = |e: &Ext4| e.kept.iter().map(|(n, k)| (*n, k.pages.clone())).collect::<Vec<_>>();
        self.ext4.as_ref().map(|e| format!("{:?} {:?}", pages(e), e.journal)).unwrap_or_default()
    }

    /// The power fails and comes back: what was safe is all there is.
    pub fn power(&mut self) {
        self.refused.clear();
        let was = self.room.as_ref().map(|r| r.all_of(&self.nodes));
        self.fails();
        if let (Some(r), Some(was)) = (&mut self.room, was) {
            r.begins_again(&self.nodes, was);
        }
    }

    fn fails(&mut self) {
        if let Some(b) = &self.btrfs {
            self.nodes = b.after_failure(ROOT).into();
            return self.settle();
        }
        if let Some(a) = &self.apfs {
            self.nodes = a.after_failure(ROOT).into();
            return self.settle();
        }
        let Some(e) = &self.ext4 else {
            self.nodes.retain(|_, f| f.names > 0);
            return;
        };
        let mut names: BTreeMap<Node, u32> = BTreeMap::from([(ROOT, 1)]);
        for n in e.files.values().filter_map(|f| f.names.as_ref()).flat_map(|d| d.values()) {
            *names.entry(*n).or_default() += 1;
        }
        let streams = |(n, f): (&Node, &'_ Safe)| names.contains_key(n).then(|| f.streams.clone());
        let hang: Vec<_> = e.files.iter().filter_map(streams).flat_map(BTreeMap::into_values).collect();
        names.extend(hang.into_iter().map(|n| (n, 1)));
        self.nodes = Shared::default();
        for (n, f) in &e.files {
            // Without a name and not cleared away: the kernel does that when it starts.
            let Some(names) = names.get(n) else { continue };
            let what = match &f.names {
                Some(d) => What::Directory(d.clone()),
                None => {
                    let mut bytes = vec![0; f.size];
                    for (p, b) in e.blocks.get(n).into_iter().flatten() {
                        let at = (*p as usize * e.page).min(f.size);
                        let end = (at + b.len()).min(f.size);
                        bytes[at..end].copy_from_slice(&b[..end - at]);
                    }
                    What::File(bytes.into())
                }
            };
            self.nodes.insert(
                *n,
                File {
                    what,
                    names: *names,
                    mode: f.mode,
                    changed: f.changed,
                    attributes: f.attributes.clone(),
                    streams: f.streams.clone(),
                },
            );
        }
        self.settle();
    }
}

impl Ext4 {
    /// The file was made just now, with these contents.
    fn has_with_it(&mut self, n: Node, bytes: &[u8]) {
        if let Some(Change::New { size, .. }) = self.journal.last_mut().map(|e| &mut e.change) {
            *size = bytes.len();
        }
        let pages: BTreeMap<_, _> = (0..).zip(bytes.chunks(self.page).map(|b| b.to_vec())).collect();
        self.kept.insert(n, Kept { size: bytes.len(), placed: pages.keys().copied().collect(), ..Kept::default() });
        self.blocks.insert(n, pages.into());
    }

    fn commit(&mut self, Entry { of, change }: Entry) {
        let point = |files: &mut BTreeMap<Node, Safe>, d: &Node, name: String, to: Option<Node>| {
            if let Some(d) = files.get_mut(d) {
                match (d.names.as_mut(), to) {
                    (Some(names), Some(n)) => _ = names.insert(name, n),
                    (Some(names), None) => _ = names.remove(&name),
                    (None, Some(n)) => _ = d.streams.insert(name, n),
                    (None, None) => d.streams.retain(|k, _| letters::large(k) != letters::large(&name)),
                }
            }
        };
        match change {
            Change::New { directory, size, name, mode, changed } => {
                self.files.insert(
                    of,
                    Safe {
                        names: directory.then(BTreeMap::new),
                        streams: BTreeMap::new(),
                        size,
                        mode,
                        changed,
                        attributes: vec![],
                    },
                );
                point(&mut self.files, &name.0, name.1, Some(of));
            }
            Change::Names(names) => {
                for (d, name, to) in names {
                    point(&mut self.files, &d, name, to);
                }
            }
            Change::Size { size, changed } | Change::Cut { size, changed } => {
                let f = self.files.get_mut(&of).expect("it was new before");
                if size < f.size {
                    let keep = size.div_ceil(self.page) as u32;
                    self.blocks.entry(of).or_default().retain(|p, _| *p < keep);
                }
                (f.size, f.changed) = (size, changed);
            }
            Change::Mode(mode) => self.files.get_mut(&of).expect("the same").mode = mode,
            Change::Attributes(all) => self.files.get_mut(&of).expect("the same").attributes = all,
            Change::Placed(p, count) => {
                if let Some((n, _, bytes)) = self.arrived.remove(&count) {
                    self.blocks.entry(n).or_default().insert(p, bytes);
                }
            }
        }
    }

    /// For who looks at it: how many changes the journal holds, and pages that aren't on the disk.
    pub fn waiting(&self) -> (usize, usize) {
        (self.journal.len(), self.kept.values().map(|k| k.pages.len()).sum())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// This is how a macOS 26.6 listed them.
    #[test]
    fn a_macs_directory_is_listed_by_a_sum_over_each_name() {
        let real = ["apple", "two 2", "kiwi", "1one", "zebra", "e\u{301}", "_under", "Mango", "caf\u{e9}", "Banana"];
        let mut names = real;
        names.sort();
        names.sort_by_key(|n| apfs_order(n));
        assert_eq!(names, real);
    }

    /// As on ext4, where each disk has an order of its own.
    #[test]
    fn a_seed_gives_a_directory_of_linuxs_another_order() {
        let mut d = Disk::default();
        "abcdefgh".chars().for_each(|c| d.put(&format!("/{c}"), vec![]).unwrap());
        let root = Place::Node(ROOT);
        let sorted = d.listed(&root).unwrap();
        assert!(sorted.is_sorted());
        d.salt = 3;
        let mut other = d.listed(&root).unwrap();
        assert_ne!(other, sorted);
        other.sort();
        assert_eq!(other, sorted);
    }

    const PAGE: usize = 4;

    /// The disk with these files, all safe.
    fn disk(files: &[(&str, &[u8])]) -> Disk {
        let mut d = Disk::default();
        for (n, b) in files {
            d.put(n, b.to_vec()).unwrap();
        }
        d.with_ext4(PAGE);
        d
    }

    fn at(d: &Disk, path: &str) -> Option<Node> {
        match d.find(path) {
            Ok(Place::Node(n)) => Some(n),
            _ => None,
        }
    }

    fn shown(d: &Disk, paths: &[&str]) -> String {
        let one = |p: &&str| match at(d, p) {
            None => "-".to_string(),
            Some(n) => {
                let b = d.bytes(&Place::Node(n)).unwrap();
                format!("[{}]", b.iter().map(|b| b.to_string()).collect::<String>())
            }
        };
        paths.iter().map(one).collect::<Vec<_>>().join(" ")
    }

    /// Every way that the disk's own doings can come between a program's calls, and the power fail after any: what
    /// these files are then. Each state is gone on from once.
    fn after_power(start: Disk, calls: &[&dyn Fn(&mut Disk)], paths: &[&str]) -> BTreeSet<String> {
        let (mut out, mut seen) = (BTreeSet::new(), BTreeSet::new());
        let mut to_do = vec![(start, 0)];
        while let Some((d, done)) = to_do.pop() {
            if !seen.insert(serde_json::to_string(&(&d, done)).unwrap()) {
                continue;
            }
            let mut dark = d.clone();
            dark.power();
            out.insert(shown(&dark, paths));
            if let Some(call) = calls.get(done) {
                let mut next = d.clone();
                call(&mut next);
                to_do.push((next, done + 1));
            }
            for o in d.can() {
                let mut next = d.clone();
                assert!(next.own(o));
                to_do.push((next, done));
            }
        }
        out
    }

    fn are(got: BTreeSet<String>, expected: &[&str]) {
        assert_eq!(got.iter().map(|s| s.as_str()).collect::<Vec<_>>(), {
            let mut e = expected.to_vec();
            e.sort();
            e
        });
    }

    fn new(path: &'static str) -> impl Fn(&mut Disk) {
        move |d| {
            d.make((ROOT, &path[1..]), false, 0o644, 0);
        }
    }
    fn write(path: &'static str, from: usize, bytes: &'static [u8]) -> impl Fn(&mut Disk) {
        move |d| d.write(at(d, path).unwrap(), from, bytes, 0)
    }
    fn resize(path: &'static str, size: usize) -> impl Fn(&mut Disk) {
        move |d| d.resize(at(d, path).unwrap(), size, 0)
    }
    fn sync(path: &'static str) -> impl Fn(&mut Disk) {
        move |d| d.sync(at(d, path).unwrap(), false)
    }
    fn rename(from: &'static str, to: &'static str) -> impl Fn(&mut Disk) {
        move |d| {
            d.rename((ROOT, &from[1..]), (ROOT, &to[1..]), 0).unwrap();
        }
    }

    /// The disk with these files, all safe, on btrfs.
    fn on_btrfs(files: &[(&str, &[u8])]) -> Disk {
        let mut d = disk(files);
        d.ext4 = None;
        d.with_btrfs(PAGE);
        d
    }

    /// The same on APFS, with a drive that has a memory.
    fn on_apfs(files: &[(&str, &[u8])]) -> Disk {
        let mut d = disk(files);
        d.ext4 = None;
        d.with_apfs(PAGE);
        d
    }

    fn folder(path: &'static str) -> impl Fn(&mut Disk) {
        move |d| {
            d.make((ROOT, &path[1..]), true, 0o755, 0);
        }
    }

    // The outcomes are those that failures of a real ext4's disk gave.

    #[test]
    fn a_page_that_the_drive_was_writing_is_old_and_new_by_sectors_after_a_failure() {
        let mut d = Disk::default();
        d.with_ext4(4096);
        let a = d.make((ROOT, "a"), false, 0o644, 0);
        d.write(a, 0, &[1; 5000], 0);
        assert!(!d.tear(a, 0, 0, 512), "a new page is there whole or not at all");
        d.full_sync(a);
        d.write(a, 0, &[2; 6000], 0);
        assert!(!d.tear(a, 0, 0, 100) && !d.tear(a, 0, 4096, 4608) && !d.tear(a, 2, 0, 512));
        assert!(d.tear(a, 0, 512, 1024) && d.tear(a, 1, 0, 1024));
        let after = |d: &Disk| {
            let mut dark = d.clone();
            dark.power();
            let What::File(b) = &dark.nodes[&at(&dark, "/a").unwrap()].what else { panic!() };
            b.to_vec()
        };
        // The new size isn't safe yet.
        let torn = [vec![1; 512], vec![2; 512], vec![1; 3072], vec![2; 904]].concat();
        assert_eq!(after(&d), torn);
        // It was in the middle of it, and goes on.
        assert!(d.own(Own::Page(a, 0)));
        assert_eq!(after(&d)[..4096], [2; 4096]);
        assert!(!d.tear(a, 0, 0, 512));
    }

    #[test]
    fn an_attribute_after_a_failure_is_as_safe_as_a_mode_and_goes_along_with_a_copy() {
        let old: [(&str, &[u8]); 1] = [("/a", &[1])];
        for mut d in [disk(&old), on_btrfs(&old), on_apfs(&old)] {
            let a = at(&d, "/a").unwrap();
            let has = |d: &Disk, name| d.nodes[&at(d, "/a").unwrap()].attribute(name).cloned();
            let after_power = |d: &Disk| {
                let mut dark = d.clone();
                dark.power();
                has(&dark, "user.x")
            };
            d.set_attribute(a, "user.x", Some(vec![1])).unwrap();
            assert_eq!((has(&d, "user.x"), after_power(&d)), (Some(vec![1]), None));
            d.full_sync(a);
            assert_eq!(after_power(&d), Some(vec![1]));
            d.set_attribute(a, "user.x", None).unwrap();
            assert_eq!((has(&d, "user.x"), after_power(&d)), (None, Some(vec![1])));
            while let Some(o) = d.can().first() {
                d.own(*o);
            }
            assert_eq!(after_power(&d), None);
            d.set_attribute(a, "user.x", Some(vec![2])).unwrap();
            d.copy(a, (ROOT, "b"), 0);
            assert_eq!(d.nodes[&at(&d, "/b").unwrap()].attributes, [("user.x".to_string(), vec![2])]);
        }
    }

    /// As measured on a real ext4 with inodes of 256 bytes and blocks of 4096.
    #[test]
    fn ext4_has_room_for_so_many_bytes_of_attributes() {
        let most = |before: usize, name: &str| {
            let fits = |n: &usize| {
                let mut d = disk(&[("/a", &[])]);
                let a = at(&d, "/a").unwrap();
                if before > 0 {
                    d.set_attribute(a, "user.one", Some(vec![1; before])).unwrap();
                }
                d.set_attribute(a, name, Some(vec![1; *n])).is_ok()
            };
            (1..5000).take_while(fits).last().unwrap()
        };
        let all = [
            (0, "user.big"),
            (0, "user.b"),
            (0, "user.biggerer"),
            (50, "user.big"),
            (200, "user.big"),
            (2000, "user.big"),
        ];
        assert_eq!(all.map(|(before, name)| most(before, name)), [4040, 4040, 4036, 4040, 3820, 2020]);
    }

    #[test]
    fn a_new_file_after_a_failure_is_absent_or_empty_or_noughts_or_whole() {
        let got = after_power(disk(&[]), &[&new("/a"), &write("/a", 0, &[1, 2, 3])], &["/a"]);
        are(got, &["-", "[]", "[000]", "[123]"]);
    }

    #[test]
    fn a_write_in_place_after_a_failure_is_old_or_new_page_by_page() {
        let got = after_power(disk(&[("/a", &[1; 8])]), &[&write("/a", 0, &[2; 8])], &["/a"]);
        are(got, &["[11111111]", "[11112222]", "[22221111]", "[22222222]"]);
    }

    #[test]
    fn a_file_replaced_by_a_rename_after_a_failure_is_old_or_new_or_noughts_and_never_empty() {
        let calls: [&dyn Fn(&mut Disk); 3] = [&new("/b"), &write("/b", 0, &[2, 2, 2]), &rename("/b", "/a")];
        let got = after_power(disk(&[("/a", &[1, 1])]), &calls, &["/a"]);
        are(got, &["[000]", "[11]", "[222]"]);
        // Synced first, as careful programs do: old or new.
        let calls: [&dyn Fn(&mut Disk); 4] = [calls[0], calls[1], &sync("/b"), calls[2]];
        let got = after_power(disk(&[("/a", &[1, 1])]), &calls, &["/a"]);
        are(got, &["[11]", "[222]"]);
        // Onto a name that wasn't there it can be empty.
        let calls: [&dyn Fn(&mut Disk); 3] = [&new("/b"), &write("/b", 0, &[2, 2, 2]), &rename("/b", "/c")];
        let got = after_power(disk(&[]), &calls, &["/b", "/c"]);
        are(got, &["- -", "- []", "- [000]", "- [222]", "[000] -", "[222] -", "[] -"]);
    }

    #[test]
    fn an_append_after_a_failure_can_end_with_its_first_page_or_in_noughts() {
        let got = after_power(disk(&[("/a", &[1, 1])]), &[&write("/a", 2, &[2, 2, 2])], &["/a"]);
        are(got, &["[11]", "[1122]", "[1100]", "[11222]", "[11002]", "[11220]", "[11000]"]);
    }

    #[test]
    fn a_cut_after_a_failure_shows_no_old_bytes_past_its_new_end() {
        let calls: [&dyn Fn(&mut Disk); 2] = [&resize("/a", 1), &resize("/a", 7)];
        let got = after_power(disk(&[("/a", &[1; 7])]), &calls, &["/a"]);
        // The fourth never was cut by the journal, and the cleared end of its page had arrived already.
        are(got, &["[1111111]", "[1]", "[1000000]", "[1000111]"]);
    }

    #[test]
    fn names_after_a_failure_are_those_of_one_moment_and_contents_are_not() {
        let got = after_power(disk(&[]), &[&new("/a"), &new("/b")], &["/a", "/b"]);
        are(got, &["- -", "[] -", "[] []"]);
        let got = after_power(disk(&[("/a", &[1])]), &[&write("/a", 0, &[2]), &new("/b")], &["/a", "/b"]);
        are(got, &["[1] -", "[2] -", "[1] []", "[2] []"]);
    }

    #[test]
    fn what_is_written_into_a_hole_shows_only_with_the_names_made_before_it() {
        // Over what was there it needs no journal, and can be there without the name.
        let mut d = disk(&[("/a", &[])]);
        resize("/a", 4)(&mut d);
        d.sync(at(&d, "/a").unwrap(), false);
        let got = after_power(d, &[&new("/b"), &write("/a", 0, &[2; 4])], &["/a", "/b"]);
        are(got, &["[0000] -", "[0000] []", "[2222] []"]);
    }

    #[test]
    fn what_was_synced_is_there_after_a_failure_and_takes_earlier_names_along() {
        let mut d = disk(&[]);
        for call in [&new("/x") as &dyn Fn(&mut Disk), &new("/a"), &write("/a", 0, &[1; 6]), &sync("/a")] {
            call(&mut d);
        }
        are(after_power(d, &[], &["/x", "/a"]), &["[] [111111]"]);
        // Written over in place: no name or size changes, and it is there all the same.
        let mut d = disk(&[("/a", &[1; 6])]);
        write("/a", 0, &[2; 6])(&mut d);
        sync("/a")(&mut d);
        are(after_power(d, &[], &["/a"]), &["[222222]"]);
        // fdatasync doesn't make safe that a name was taken away.
        let mut d = disk(&[("/a", &[1])]);
        let n = d.unlink((ROOT, "a"), false, 0).unwrap();
        d.write(n, 0, &[2], 0);
        d.sync(n, true);
        are(after_power(d, &[], &["/a"]), &["[2]", "-"]);
    }

    #[test]
    fn all_that_a_power_cut_can_leave_now_is_told_at_once() {
        let calls: [&dyn Fn(&mut Disk); 7] = [
            &new("/a"),
            &write("/a", 0, &[1; 6]),
            &write("/b", 0, &[2; 6]),
            &resize("/b", 1),
            &write("/b", 3, &[3; 3]),
            &rename("/a", "/b"),
            &sync("/b"),
        ];
        let start: [(&str, &[u8]); 1] = [("/b", &[9; 6])];
        let steps = [disk(&start), on_btrfs(&start), on_apfs(&start)].map(|d| {
            calls.iter().scan(d, |d, call| {
                call(d);
                Some(d.clone())
            })
        });
        for (i, d) in steps.into_iter().flatten().enumerate() {
            let told = d.after_power_cuts("/", 10_000).unwrap();
            // As often as they are different, and the first is that where the disk did nothing more.
            let mut now = d.clone();
            now.power();
            let one = |c: &Contents, p: &str| match c.get(p) {
                Some(Some(b)) => format!("[{}]", b.iter().map(|b| b.to_string()).collect::<String>()),
                _ => "-".to_string(),
            };
            let told: Vec<String> = told.iter().map(|c| format!("{} {}", one(c, "/a"), one(c, "/b"))).collect();
            assert_eq!(told[0], shown(&now, &["/a", "/b"]), "after call {i}");
            let set: BTreeSet<String> = told.iter().cloned().collect();
            assert_eq!((set.len(), set), (told.len(), after_power(d.clone(), &[], &["/a", "/b"])), "after call {i}");
        }
        // A file that is idle isn't copied with each state, unless it is asked for or can come back to the directory.
        let start: [(&str, &[u8]); 3] = [("/d/a", &[1; 6]), ("/e/b", &[2; 6]), ("/e/c", &[3; 6])];
        for mut d in [disk(&start), on_btrfs(&start)] {
            let (from, to) = (at(&d, "/d").unwrap(), at(&d, "/e").unwrap());
            d.rename((from, "a"), (to, "a"), 0).unwrap();
            let slim = d.without_idle_files("/d/");
            assert_eq!(shown(&slim, &["/e/a", "/e/b", "/e/c"]), "[111111] [] []");
            let back = Contents::from([("/d/a".to_string(), Some(vec![1; 6]))]);
            assert_eq!(d.after_power_cuts("/d", 10), Some(vec![back, Contents::new()]));
        }
        // Five new files of a page each: 3 to the fifth ways of being empty, noughts or whole, and not 5 orders of them all.
        let mut d = disk(&[]);
        for path in ["/1", "/2", "/3", "/4", "/5"] {
            new(path)(&mut d);
            write(path, 0, &[1])(&mut d);
        }
        assert_eq!(d.after_power_cuts("/", 1500).unwrap().iter().filter(|c| c.contains_key("/5")).count(), 243);
        let mut d = disk(&[("/b", &[9; 6])]);
        // It says so if it is too much.
        write("/b", 0, &[4; 6])(&mut d);
        assert_eq!(d.after_power_cuts("/", 1), None);
    }

    #[test]
    fn a_cut_file_is_sent_off_by_its_last_close() {
        let mut d = disk(&[("/a", &[1])]);
        resize("/a", 0)(&mut d);
        write("/a", 0, &[2])(&mut d);
        assert!(d.can().iter().any(|o| matches!(o, Own::Send(_))));
        d.closed(at(&d, "/a").unwrap());
        assert!(!d.can().iter().any(|o| matches!(o, Own::Send(_))));
    }

    #[test]
    fn paths_and_names_go_wrong_as_posix_says() {
        let mut d = disk(&[("/d/f", &[1]), ("/e/g/h", &[2])]);
        assert_eq!(d.find("/d/../d/./f"), d.find("//d/f"));
        assert_eq!(d.real("/d/../e//g/."), Ok("/e/g".into()));
        assert_eq!(d.find("/nope/f"), Err("ENOENT"));
        assert_eq!(d.find("/d/f/x"), Err("ENOTDIR"));
        assert_eq!(d.find("/d/f/"), Err("ENOTDIR"));
        let (dir, e) = (at(&d, "/d").unwrap(), at(&d, "/e").unwrap());
        assert_eq!(d.unlink((ROOT, "d"), false, 0), Err("EISDIR"));
        assert_eq!(d.unlink((ROOT, "d"), true, 0), Err("ENOTEMPTY"));
        assert_eq!(d.unlink((dir, "f"), true, 0), Err("ENOTDIR"));
        assert_eq!(d.rename((ROOT, "e"), (at(&d, "/e/g").unwrap(), "e"), 0), Err("EINVAL"));
        assert_eq!(d.rename((ROOT, "d"), (e, "g"), 0), Err("ENOTEMPTY"));
        assert_eq!(d.rename((dir, "f"), (ROOT, "e"), 0), Err("EISDIR"));
    }

    /// 24 programs of a few calls, and what a failure right after left on a real btrfs, Linux 6.18, that had written nothing
    /// by itself. Pages here have 4 bytes, not 4096.
    #[test]
    fn what_fsync_makes_safe_on_btrfs_is_what_a_real_one_did() {
        type Call = Box<dyn Fn(&mut Disk)>;
        const OLD: &[u8] = &[1; 10];
        const NEW: &[u8] = &[2; 10];
        fn is(path: &'static str, bytes: &'static [u8]) -> Vec<Call> {
            vec![Box::new(new(path)), Box::new(write(path, 0, bytes))]
        }
        fn synced(path: &'static str, bytes: &'static [u8]) -> Vec<Call> {
            let mut all = is(path, bytes);
            all.push(Box::new(sync(path)));
            all
        }
        fn one(call: impl Fn(&mut Disk) + 'static) -> Vec<Call> {
            vec![Box::new(call)]
        }
        let all = || one(|d: &mut Disk| while d.can().first().is_some_and(|o| d.own(*o)) {});
        let within = |d: &Disk, folder: &str| at(d, folder).unwrap();
        let root = || one(|d: &mut Disk| d.sync(ROOT, false));
        let other = || synced("/other", &[9]);
        let rm = || one(|d: &mut Disk| assert!(d.unlink((ROOT, "old"), false, 0).is_ok()));
        let mv = |a, b| one(rename(a, b));
        let cut = |n| one(resize("/old", n));
        let in_folder = move |d: &mut Disk| {
            let f = within(d, "/folder");
            d.make((f, "new"), false, 0o644, 0);
            d.write(at(d, "/folder/new").unwrap(), 0, NEW, 0);
        };
        let a_and_b = move |d: &mut Disk| {
            let (a, b) = (within(d, "/a"), within(d, "/b"));
            d.rename((ROOT, "old"), (a, "new"), 0).unwrap();
            let x = d.make((b, "x"), false, 0o644, 0);
            d.write(x, 0, &[8], 0);
            d.sync(x, false);
            d.sync(b, false);
        };
        let cases: Vec<(&str, Vec<Vec<Call>>, &str)> = vec![
            ("cut, other synced", vec![cut(1), other()], "old:1111111111"),
            ("cut, synced", vec![cut(1), one(sync("/old"))], "old:1"),
            (
                "cut, unchanged synced",
                vec![is("/kept", &[8]), all(), cut(1), one(sync("/kept"))],
                "kept:8 old:1111111111",
            ),
            (
                "changed, cut, changed synced",
                vec![is("/kept", &[8]), cut(1), one(sync("/kept"))],
                "kept:8 old:1111111111",
            ),
            ("cut twice, synced between", vec![cut(5), one(sync("/old")), cut(1), other()], "old:11111"),
            ("new, folder synced", vec![is("/new", NEW), root()], "new: old:1111111111"),
            (
                "moved aside, new synced",
                vec![mv("/old", "/aside"), synced("/old", NEW)],
                "aside:1111111111 old:2222222222",
            ),
            (
                "linked, synced",
                vec![one(|d: &mut Disk| d.link(at(d, "/old").unwrap(), (ROOT, "link"), 0).unwrap()), one(sync("/old"))],
                "link:1111111111 old:1111111111",
            ),
            ("new, other synced", vec![is("/new", NEW), other()], "old:1111111111"),
            ("new, synced", vec![synced("/new", NEW)], "new:2222222222 old:1111111111"),
            (
                "new in new folder, synced",
                vec![one(folder("/folder")), one(in_folder), one(sync("/folder/new"))],
                "folder/ folder/new:2222222222 old:1111111111",
            ),
            ("longer, other synced", vec![one(write("/old", 10, NEW)), other()], "old:1111111111"),
            ("longer, synced", vec![one(write("/old", 10, NEW)), one(sync("/old"))], "old:11111111112222222222"),
            ("over, other synced", vec![one(write("/old", 0, NEW)), other()], "old:1111111111"),
            ("synced, renamed", vec![synced("/part", NEW), mv("/part", "/old")], "old:1111111111 part:2222222222"),
            (
                "synced, renamed, other synced",
                vec![synced("/part", NEW), mv("/part", "/old"), other()],
                "old:2222222222",
            ),
            (
                "synced, renamed, folder synced",
                vec![synced("/part", NEW), mv("/part", "/old"), root()],
                "old:2222222222",
            ),
            ("renamed, other synced", vec![is("/part", NEW), mv("/part", "/old"), other()], "old:1111111111"),
            ("renamed, folder synced", vec![is("/part", NEW), mv("/part", "/old"), root()], "old:"),
            ("renamed away, other synced", vec![mv("/old", "/new"), other()], "old:1111111111"),
            ("deleted, other synced", vec![rm(), other()], "old:1111111111"),
            ("deleted, folder synced", vec![rm(), root()], ""),
            (
                "two renames, folder of the second synced",
                vec![one(folder("/a")), one(folder("/b")), all(), one(a_and_b)],
                "a/ b/ b/x:8 old:1111111111",
            ),
        ];
        for (name, calls, expected) in cases {
            let mut d = on_btrfs(&[("/old", OLD)]);
            calls.iter().flatten().for_each(|c| c(&mut d));
            d.power();
            let one = |(path, _, f): (String, Node, &File)| match &f.what {
                What::File(b) => format!("{}:{}", &path[1..], b.iter().map(|b| b.to_string()).collect::<String>()),
                What::Directory(_) => format!("{}/", &path[1..]),
            };
            let there = d.all().into_iter().filter(|f| !["/", "/other", "/tmp"].contains(&&*f.0)).map(one);
            assert_eq!(there.collect::<Vec<_>>().join(" "), expected, "{name}");
        }
    }

    /// By the source, not seen: whatever arrives brings the size that the file has by then, so what lies between may be
    /// missing.
    #[test]
    fn a_file_on_btrfs_after_a_failure_can_have_noughts_where_a_page_had_not_arrived() {
        let got = after_power(on_btrfs(&[]), &[&new("/a"), &write("/a", 0, &[1, 2, 3])], &["/a"]);
        are(got, &["-", "[]", "[123]"]);
        let got = after_power(on_btrfs(&[]), &[&new("/a"), &write("/a", 0, &[1, 1, 1, 1, 2])], &["/a"]);
        are(got, &["-", "[]", "[11110]", "[00002]", "[11112]"]);
    }

    #[test]
    fn on_a_mac_fsync_between_two_writes_doesnt_keep_them_in_order_and_a_full_sync_does() {
        let old: [(&str, &[u8]); 2] = [("/a", &[1]), ("/b", &[1])];
        let full = |d: &mut Disk| d.full_sync(at(d, "/a").unwrap());
        let calls: [&dyn Fn(&mut Disk); 3] = [&write("/a", 0, &[2]), &sync("/a"), &write("/b", 0, &[2])];
        let got = after_power(on_apfs(&old), &calls, &["/a", "/b"]);
        are(got, &["[1] [1]", "[1] [2]", "[2] [1]", "[2] [2]"]);
        let got = after_power(on_apfs(&old), &[calls[0], &full, calls[2]], &["/a", "/b"]);
        are(got, &["[1] [1]", "[2] [1]", "[2] [2]"]);
        // The drive writes all that it has, of any file.
        let mut d = on_apfs(&old);
        [calls[0], calls[1]].iter().for_each(|c| c(&mut d));
        d.full_sync(at(&d, "/b").unwrap());
        d.power();
        assert_eq!(shown(&d, &["/a"]), "[2]");
    }

    /// Seen when a macOS 26 was killed: with a sync after each record files had an older size, or none.
    #[test]
    fn on_a_mac_what_was_added_to_a_file_and_synced_is_lost_until_the_disk_saves_its_size() {
        let mut d = on_apfs(&[("/a", &[1])]);
        write("/a", 1, &[2])(&mut d);
        sync("/a")(&mut d);
        let drive = |d: &mut Disk| {
            while let Some(o) = d.can().into_iter().find(|o| matches!(o, Own::Written(_))) {
                d.own(o);
            }
        };
        drive(&mut d);
        let mut dark = d.clone();
        dark.power();
        assert_eq!(shown(&dark, &["/a"]), "[1]");
        assert!(d.own(Own::Commit));
        drive(&mut d);
        d.power();
        assert_eq!(shown(&d, &["/a"]), "[12]");
    }

    #[test]
    fn on_a_mac_names_after_a_failure_are_those_of_one_moment_and_pages_come_one_by_one() {
        let calls: [&dyn Fn(&mut Disk); 4] = [&new("/b"), &write("/b", 0, &[2, 2]), &sync("/b"), &rename("/b", "/a")];
        let got = after_power(on_apfs(&[("/a", &[1])]), &calls, &["/a", "/b"]);
        // The last: the drive has the new name, and not yet what it was given before it.
        are(got, &["[1] -", "[1] []", "[1] [00]", "[1] [22]", "[22] -", "[00] -"]);
        let got = after_power(on_apfs(&[("/a", &[1; 8])]), &[&write("/a", 0, &[2; 8])], &["/a"]);
        are(got, &["[11111111]", "[11112222]", "[22221111]", "[22222222]"]);
    }

    #[test]
    fn on_a_mac_what_was_cut_off_doesnt_come_back_and_a_copy_is_as_safe_as_what_it_was_made_of() {
        let calls: [&dyn Fn(&mut Disk); 2] = [&resize("/a", 2), &resize("/a", 6)];
        let got = after_power(on_apfs(&[("/a", &[1; 6])]), &calls, &["/a"]);
        are(got, &["[111111]", "[11]", "[00]", "[110000]", "[000000]"]);
        let copy = |d: &mut Disk| d.copy(at(d, "/a").unwrap(), (ROOT, "b"), 0);
        let got = after_power(on_apfs(&[("/a", &[1])]), &[&copy, &write("/a", 0, &[2])], &["/a", "/b"]);
        are(got, &["[1] -", "[1] [1]", "[2] [1]", "[0] [1]"]);
    }

    #[test]
    fn on_a_mac_a_name_in_other_letters_is_the_same_and_the_first_stays() {
        let mut d = Disk { system: System::Mac, ..Disk::default() };
        d.put("/Abc", vec![1]).unwrap();
        d.put("/aBC", vec![2]).unwrap();
        assert_eq!(
            (d.names(&Place::Node(ROOT)).unwrap(), d.real("/ABC/").is_err()),
            (vec!["Abc".into(), "tmp".into()], true)
        );
        assert_eq!((shown(&d, &["/abc"]), d.real("/abc").unwrap()), ("[2]".into(), "/Abc".into()));
        // Only another way to write it: the file gets it.
        d.rename((ROOT, "abc"), (ROOT, "abC"), 0).unwrap();
        assert_eq!(d.real("/ABC").unwrap(), "/abC");
        let n = at(&d, "/abc").unwrap();
        assert_eq!(d.unlink((ROOT, "ABC"), false, 0), Ok(n));
        assert_eq!(d.find("/abC"), Err("ENOENT"));
    }

    /// 128 that take two units each are one too many. The limit on Linux is one of bytes.
    #[test]
    fn a_mac_counts_a_names_units_of_utf_16() {
        let finds = |system, name: String| Disk { system, ..Disk::default() }.find(&format!("/{name}")).unwrap_err();
        for (letters, answer) in
            [("😀".repeat(127), "ENOENT"), ("😀".repeat(128), "ENAMETOOLONG"), ("é".repeat(255), "ENOENT")]
        {
            assert_eq!(finds(System::Mac, letters), answer);
        }
        assert_eq!(finds(System::Linux, "é".repeat(128)), "ENAMETOOLONG");
    }

    /// Unlike a file's contents, which can be missing where its name is safe.
    #[test]
    fn after_a_power_cut_a_link_is_whole_or_not_there() {
        for with in [Disk::with_ext4, Disk::with_btrfs, Disk::with_apfs] {
            let mut d = Disk::default();
            d.put("/d/f", vec![1]).unwrap();
            with(&mut d, PAGE);
            let folder = at(&d, "/d").unwrap();
            // More than a page.
            d.make_link((folder, "link"), "/d/../d/f", 0);
            let is_there = |left: &Contents| left.get("/d/link").cloned();
            let mut left: Vec<_> = d.after_power_cuts("/d", 1000).unwrap().iter().map(is_there).collect();
            left.sort();
            left.dedup();
            assert_eq!(left, [None, Some(Some(b"/d/../d/f".to_vec()))]);
            d.full_sync(folder);
            d.power();
            assert_eq!(
                is_there(&d.after_power_cuts("/d", 1).unwrap()[0]),
                left[1],
                "{:?} {:?}",
                d.ext4.is_some(),
                d.btrfs.is_some()
            );
            assert_eq!(shown(&d, &["/d/link"]), "[1]");
            assert!(matches!(d.itself("/d/link"), Ok(Place::Node(n)) if d.is_link(n)));
        }
    }

    #[test]
    fn a_sockets_name_stays_one_when_its_mode_is_changed() {
        let mut d = Disk::default();
        let n = d.make((ROOT, "s"), false, 0o140755, 0);
        d.set_mode(n, 0o600);
        assert_eq!(d.nodes[&n].mode, 0o140600);
    }
}
