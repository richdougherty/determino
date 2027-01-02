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
//! The rules were read from Linux 6.12 and seen on 6.18. Simple: one user owns all, there is room unless a script says how much
//! (`disk/room.rs`), a page goes to the disk whole unless a script [tears](Disk::tear) it, and ext4's journal has no times by themselves:
//! they are safe with a new size, or when the file is synced.
//!
//! It knows nothing of processes and of who has what open. An inner part of
//! [determino](https://github.com/richdougherty/determino), without promises about its interface.
#![forbid(unsafe_code)]

pub mod apfs;
pub mod attributes;
pub mod btrfs;
mod durable;
mod ext4;
pub mod letters;
mod paths;
pub mod room;
pub mod streams;
pub mod system;
#[cfg(test)]
mod tests;
pub mod windows;

pub use durable::PageState;
pub use ext4::Ext4;

use crate::apfs::Apfs;
use crate::attributes::Attributes;
use crate::btrfs::Btrfs;
use crate::ext4::*;
use crate::room::Room;
use crate::system::System;
use determino_base::clock::BEGINNING;
use determino_base::modules::Image;
pub use determino_base::places::{Device, Node, Place};
use determino_base::shared::Shared;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// The number of `/`.
pub const ROOT: Node = 1;

/// What a file's mode can hold: POSIX's nine bits, and what Windows keeps.
const MODE: u32 = 0o777 | 0x37 << 16;

/// The bits above them, which are nobody's to change: a socket, or a link, whose contents are the path that it leads to.
const KIND: u32 = 0o170000;
const LINK: u32 = 0o120000;
/// Linux goes through so many of them for one path.
const MOST_LINKS: usize = 40;

/// The name POSIX gives an error.
pub type Error = &'static str;

/// Whose a file is, or a process: the numbers of a user and of a group. 0 is root.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Owner {
    pub user: u32,
    pub group: u32,
}

impl Owner {
    pub const ROOT: Owner = Owner { user: 0, group: 0 };

    pub fn is_root(&self) -> bool {
        *self == Owner::ROOT
    }

    /// The first user of a machine.
    pub fn first(system: System) -> Owner {
        match system {
            System::Linux => Owner::numbered(system, 1000),
            System::Mac => Owner::numbered(system, 501),
            // Simple: nobody is asked whose a file is there.
            System::Windows => Owner::ROOT,
        }
    }

    /// A user with a group of their own on Linux, and everybody's on a Mac.
    pub fn numbered(system: System, user: u32) -> Owner {
        let is_staff = system == System::Mac && user > 0;
        Owner { user, group: if is_staff { 20 } else { user } }
    }
}

/// What is root's of all that whoever sets a machine up puts in `/`.
const OF_ROOT: [&str; 12] =
    ["bin", "etc", "home", "lib", "opt", "private", "root", "run", "srv", "usr", "var", "Users"];

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct File {
    pub what: FileKind,
    /// How many names lead to it.
    pub names: u32,
    /// Who may: the nine bits of POSIX's. On Windows also what else it keeps, above them.
    pub mode: u32,
    /// On Windows nobody in particular.
    #[serde(default, skip_serializing_if = "Owner::is_root")]
    pub owner: Owner,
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

/// What `stat` says of a file.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct About {
    /// Its mode, number, how many names, size and time.
    pub words: Vec<i64>,
    pub owner: Owner,
    /// The number of the device that it is on: 0 but for a file of the host's.
    pub device: i64,
}

impl About {
    /// Of something that isn't on the disk.
    pub fn of(words: Vec<i64>) -> About {
        About { words, owner: Owner::ROOT, device: 0 }
    }
}

/// What a path that is only asked about gives.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Asked {
    About(About),
    Bytes(Vec<u8>),
}

/// Files by their paths; a directory has no contents, and a link has the path that it leads to.
pub type Contents = BTreeMap<String, Option<Vec<u8>>>;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum FileKind {
    File(Shared<Vec<u8>>),
    Directory(BTreeMap<String, Node>),
}

const DEVICES: [(&str, Device); 5] = [
    ("full", Device::Full),
    ("null", Device::Null),
    ("random", Device::Random),
    ("urandom", Device::Urandom),
    ("zero", Device::Zero),
];

/// The longest file that is modelled, and what the run stops with at a longer one.
const MOST_BYTES: u64 = if usize::BITS < 64 { 1 << 30 } else { 16 << 30 };
pub const TOO_LONG: Error =
    if usize::BITS < 64 { "a file of more than 1 GiB in a 32-bit build" } else { "a file of more than 16 GiB" };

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
    /// Whose the machine's processes are, and so the files that they make.
    #[serde(default, skip_serializing_if = "Owner::is_root")]
    pub user: Owner,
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

/// Something that the disk or the kernel does by itself.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum BackgroundOp {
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
        if let FileKind::Directory(d) = &nodes[&n].what {
            to_do.extend(d.iter().rev().map(|(name, n)| (format!("{path}/{name}"), *n)));
        }
    }
    out
}

impl Default for Disk {
    fn default() -> Disk {
        let root = File {
            what: FileKind::Directory(BTreeMap::new()),
            names: 1,
            mode: 0o755,
            owner: Owner::ROOT,
            changed: BEGINNING,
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
            user: Owner::ROOT,
            room: None,
            refuses: BTreeSet::new(),
            refused: BTreeMap::new(),
        };
        d.make((ROOT, "tmp"), true, 0o777, BEGINNING);
        d
    }
}

/// Noughts behind it, up to so many bytes. Many at once are this computer's own fresh memory, which takes no room until it is
/// written: programs make files of gigabytes and use little of them.
fn lengthen(bytes: &mut Vec<u8>, size: usize) {
    const MANY: usize = 1 << 20;
    if size > bytes.capacity() && size - bytes.len() > MANY {
        let mut new = vec![0; size];
        new[..bytes.len()].copy_from_slice(bytes);
        *bytes = new;
    }
    bytes.resize(size, 0);
}

impl Disk {
    /// Whose the machine's processes are from now on, and the files that were their user's before, with a home.
    pub fn is_for(&mut self, user: Owner) {
        let was = std::mem::replace(&mut self.user, user);
        if !was.is_root() {
            self.nodes.values_mut().filter(|f| f.owner == was).for_each(|f| f.owner = user);
        }
        let home = self.home();
        if !self.system.is_windows() {
            let n = self.folder(home).expect("nothing else has that name");
            self.nodes.get_mut(&n).expect("just made").owner = user;
        }
        self.settle();
    }

    /// Where the user of the machine's processes is at home.
    pub fn home(&self) -> &'static str {
        match (self.system, self.user.user) {
            (System::Linux, 0) => "/root",
            (System::Linux, _) => "/home/user",
            (System::Mac, 0) => "/private/var/root",
            (System::Mac, _) => "/Users/user",
            (System::Windows, _) => "C:\\Users\\user",
        }
    }

    /// May they read (4), write (2) or run (1) it? Root may always, but run only what somebody may.
    pub fn lets(&self, n: Node, what: u32) -> bool {
        let f = &self.nodes[&n];
        let all = if matches!(f.what, FileKind::Directory(_)) { 7 } else { 6 | (f.mode & 0o111 != 0) as u32 };
        let may = match self.user {
            _ if self.system.is_windows() => f.mode >> 6,
            Owner { user: 0, .. } => all,
            Owner { user, .. } if user == f.owner.user => f.mode >> 6,
            Owner { group, .. } if group == f.owner.group => f.mode >> 3,
            _ => f.mode,
        };
        may & what == what
    }

    pub fn about(&self, place: &Place) -> About {
        let owner = if let Place::Node(n) = place { self.nodes[n].owner } else { Owner::ROOT };
        About { owner, ..About::of(self.stat(place)) }
    }

    /// Its mode, number, how many names, size and time.
    pub fn stat(&self, place: &Place) -> Vec<i64> {
        let what = |directory| if directory { 0o040000 } else { 0o100000 };
        match place {
            Place::Node(n) => {
                let f = &self.nodes[n];
                let (directory, size) = match &f.what {
                    FileKind::File(b) => (false, b.len()),
                    FileKind::Directory(_) if self.system.is_windows() => (true, 0),
                    FileKind::Directory(names) if self.system.is_mac() => (true, 32 * (names.len() + 2)),
                    FileKind::Directory(_) => (true, 4096),
                };
                vec![(what(directory) | f.mode) as i64, *n as i64, f.names as i64, size as i64, f.changed]
            }
            Place::Device(Device::Folder) => vec![0o040755, 0, 1, 4096, BEGINNING],
            Place::Device(_) => vec![0o020666, 0, 1, 0, BEGINNING],
            place => match self.bytes(place) {
                Ok(b) => vec![what(false) as i64 | 0o444, 0, 1, b.len() as i64, BEGINNING],
                Err(_) => vec![what(true) as i64 | 0o555, 0, 1, 4096, BEGINNING],
            },
        }
    }

    // Paths.

    pub fn bytes(&self, p: &Place) -> Result<&[u8], Error> {
        match p {
            Place::Node(n) => match &self.nodes[n].what {
                FileKind::File(b) => Ok(b),
                FileKind::Directory(_) => Err("EISDIR"),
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
            d = there.unwrap_or_else(|| self.put_new((d, n), true, 0o755));
        }
        Ok(d)
    }

    /// For whoever sets a machine up. It belongs to whom its directory belongs to; but what stands where everybody may make
    /// files, or in `/`, is meant for the program, and so its user's.
    fn put_new(&mut self, at: (Node, &str), directory: bool, mode: u32) -> Node {
        let above = &self.nodes[&at.0];
        let owner = match at {
            (ROOT, name) if OF_ROOT.contains(&name) => Owner::ROOT,
            (d, _) if d == ROOT || above.mode & 2 != 0 => self.user,
            _ => above.owner,
        };
        self.make_of(owner, at, directory, mode, BEGINNING)
    }

    /// On a Mac `/tmp`, `/var` and `/etc` are links into `/private`. What is there already goes along.
    pub fn links_to_private(&mut self) {
        for name in ["tmp", "var", "etc"] {
            let d = self.folder("/private").expect("nothing else has that name");
            let is_there = self.has(ROOT, name) && self.rename((ROOT, name), (d, name), BEGINNING).is_ok();
            if !is_there {
                self.make((d, name), true, 0o755, BEGINNING);
            }
            self.make_link((ROOT, name), &format!("private/{name}"), BEGINNING);
        }
    }

    /// This is safe, as whoever drives put it there. What else waits still does, but for what goes with a sync of this.
    pub fn is_put(&mut self, n: Node) {
        match self.has_unsafe() {
            true => self.full_sync(n),
            false => self.settle(),
        }
    }

    /// Whoever drives puts files there, with the directories above. They are safe.
    pub fn put(&mut self, path: &str, bytes: Vec<u8>) -> Result<(), Error> {
        let path = &self.without_links(path, true)?.into_owned();
        let (above, last) = path.trim_end_matches('/').rsplit_once('/').unwrap_or(("", path));
        if last.is_empty() {
            return Err("EISDIR");
        }
        let d = self.folder(above)?;
        self.directory(d).ok_or("ENOTDIR")?;
        let there = self.entry(d, last).map(|e| e.1);
        if there.is_some_and(|n| self.directory(n).is_some()) {
            return Err("EISDIR");
        }
        let f = there.unwrap_or_else(|| self.put_new((d, last), false, 0o644));
        self.resize(f, 0, BEGINNING);
        self.write(f, 0, &bytes, BEGINNING);
        self.is_put(f);
        Ok(())
    }

    /// The same of a directory.
    pub fn put_directory(&mut self, path: &str) -> Result<(), Error> {
        let d = self.folder(path)?;
        self.directory(d).ok_or("ENOTDIR")?;
        self.is_put(d);
        Ok(())
    }

    /// Everything in a directory is gone. Gives what has lost a name here: [`Disk::release_inode`] is for those that nobody has open.
    pub fn clear(&mut self, directory: &str) -> Result<Vec<Node>, Error> {
        let within = format!("{}/", self.without_links(directory, true)?.trim_end_matches('/'));
        let mut gone: Vec<_> =
            paths(&self.nodes).into_iter().filter(|(path, _)| path.starts_with(&within) && path != "/").collect();
        // What is in a directory goes before the directory.
        gone.sort_by_key(|(path, _)| std::cmp::Reverse(path.len()));
        for (path, n) in &gone {
            let (above, name) = path.rsplit_once('/').expect("it begins with one");
            let above = self.folder(above)?;
            self.unlink((above, name), self.directory(*n).is_some(), BEGINNING)?;
        }
        Ok(gone.into_iter().map(|(_, n)| n).collect())
    }

    /// A directory with these files, by their paths; none is a directory.
    pub fn fill(&mut self, directory: &str, files: BTreeMap<String, Option<Vec<u8>>>) -> Result<(), Error> {
        self.put_directory(directory)?;
        for (path, bytes) in files {
            match bytes {
                Some(bytes) => self.put(&path, bytes)?,
                None => self.put_directory(&path)?,
            }
        }
        Ok(())
    }

    /// When it was changed, as a program says it.
    pub fn set_time(&mut self, n: Node, at: i64) {
        self.nodes.get_mut(&n).expect("it is there").changed = at;
        if let Some(b) = &mut self.btrfs {
            b.time_changed(n);
        }
        if let Some(a) = &mut self.apfs {
            a.changed();
        }
    }

    /// A path that leads to it.
    pub fn path_of(&self, n: Node) -> Option<String> {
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
            if let FileKind::Directory(names) = &mut d.what {
                match to {
                    Some(n) => names.insert(name.into(), n),
                    None => names.remove(name),
                };
            }
        }
    }

    /// A new file that no directory has: it goes with the last who has it open.
    pub fn make_unnamed(&mut self, mode: u32, now: i64) -> Node {
        let n = self.next;
        self.next = n.checked_add(1).expect("more than 4 billion files in one run");
        let what = FileKind::File(Shared::default());
        self.nodes.insert(
            n,
            File { what, names: 0, mode, changed: now, owner: self.user, attributes: vec![], streams: BTreeMap::new() },
        );
        n
    }

    /// The name isn't there.
    pub fn make(&mut self, at: (Node, &str), directory: bool, mode: u32, now: i64) -> Node {
        // What BSD began: a new file is of its directory's group, whoever makes it.
        let group = if self.system.is_mac() { self.nodes[&at.0].owner.group } else { self.user.group };
        self.make_of(Owner { group, ..self.user }, at, directory, mode, now)
    }

    fn make_of(&mut self, owner: Owner, at: (Node, &str), directory: bool, mode: u32, now: i64) -> Node {
        let (d, name) = at;
        if let Some((file, stream)) = self.stream(name) {
            let n = self.entry(d, file).map(|e| e.1);
            let n = n.unwrap_or_else(|| self.make_of(owner, (d, file), false, mode, now));
            if stream.is_empty() {
                return n;
            }
            return self.new_stream(n, stream, mode, now);
        }
        let n = self.next;
        self.next = n.checked_add(1).expect("more than 4 billion files in one run");
        let what = if directory { FileKind::Directory(BTreeMap::new()) } else { FileKind::File(Shared::default()) };
        let streams = BTreeMap::new();
        self.nodes.insert(n, File { what, names: 1, mode, owner, changed: now, attributes: vec![], streams });
        if let (true, Some(r)) = (directory, &mut self.room) {
            r.new_directory();
        }
        self.point(d, name, Some(n), now);
        self.journal(n, Change::New { directory, size: 0, name: (d, name.into()), mode, owner, changed: now });
        if let Some(b) = &mut self.btrfs {
            b.created(d, n, directory);
        }
        n
    }

    /// A file without a name in a directory, that hangs from another by this one.
    fn new_stream(&mut self, of: Node, name: &str, mode: u32, now: i64) -> Node {
        let n = self.next;
        self.next = n.checked_add(1).expect("more than 4 billion files in one run");
        let what = FileKind::File(Shared::default());
        let (owner, streams) = (self.nodes[&of].owner, BTreeMap::new());
        self.nodes.insert(n, File { what, names: 1, mode, owner, changed: now, attributes: vec![], streams });
        self.point_stream(of, name, Some(n));
        self.journal(n, Change::New { directory: false, size: 0, name: (of, name.into()), mode, owner, changed: now });
        n
    }

    /// A link to a path, whether something is there or not. It is safe with the path in it: ext4 has that in the inode, or
    /// in a block that goes through the journal; the others beside the file's other properties. On Windows, too, the path is
    /// kept as others have it.
    pub fn make_link(&mut self, at: (Node, &str), to: &str, now: i64) -> Node {
        // macOS takes the bits from it that it takes from every new file.
        let mode = if self.system.is_mac() { 0o755 } else { 0o777 };
        let n = self.make(at, false, LINK | mode, now);
        self.nodes.get_mut(&n).expect("made").what = FileKind::File(to.as_bytes().to_vec().into());
        if let Some(e) = &mut self.ext4 {
            e.has_with_it(n, to.as_bytes());
        }
        if let Some(b) = &mut self.btrfs {
            b.init_file(n, to.as_bytes());
        }
        if let Some(a) = &mut self.apfs {
            a.init_file(n, to.as_bytes());
        }
        n
    }

    /// macOS's `clonefile`: a new file with the contents of that one, whose pages both have from now on, and its mode and
    /// time; the JDK sets neither afterwards. Root's copy is whose that was.
    pub fn copy(&mut self, n: Node, to: (Node, &str), now: i64) {
        let File { what: FileKind::File(bytes), mode, changed, attributes, .. } = &self.nodes[&n] else { return };
        let (bytes, mode, changed, attributes) = (bytes.clone(), *mode, *changed, attributes.clone());
        let new = match self.user.user {
            0 => self.make_of(self.nodes[&n].owner, to, false, mode, now),
            _ => self.make(to, false, mode, now),
        };
        self.has_attributes(new, attributes);
        let apfs = self.apfs.take();
        self.write(new, 0, &bytes, now);
        self.apfs = apfs;
        self.nodes.get_mut(&new).expect("made").changed = changed;
        if let Some(a) = &mut self.apfs {
            a.copied(n, new);
        }
    }

    /// Whether a file can have so many bytes. Simple: holes take memory here like all else, so there is an end to that.
    pub fn allows(&self, size: u64) -> Result<(), Error> {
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
    pub fn longest(&self) -> u64 {
        if self.is_like_ext4() {
            u32::MAX as u64 * 4096
        } else {
            i64::MAX as u64
        }
    }

    fn is_like_ext4(&self) -> bool {
        self.system == System::Linux && self.btrfs.is_none()
    }

    /// A directory whose end, as a seek tells it, isn't its size.
    pub fn ends_by_hash(&self, place: &Place) -> bool {
        matches!(place, Place::Node(n) if self.is_like_ext4() && self.directory(*n).is_some())
    }

    pub fn write(&mut self, n: Node, at: usize, bytes: &[u8], now: i64) {
        let Some(File { what: FileKind::File(b), changed, .. }) = self.nodes.get_mut(&n) else { return };
        if bytes.is_empty() {
            return;
        }
        let (was, end) = (b.len(), at + bytes.len());
        lengthen(b, was.max(end));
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
        let Some(File { what: FileKind::File(b), changed, .. }) = self.nodes.get_mut(&n) else { return };
        let was = b.len();
        b.truncate(size);
        lengthen(b, size);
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
        // Also if it was empty before.
        k.cut |= size == 0;
        if size < was {
            // Pages past the end go; of the last one that has a place the end is cleared, there too.
            let keep = size.div_ceil(e.page) as u32;
            k.pages.retain(|p, _| *p < keep);
            k.placed.retain(|p| *p < keep);
            k.lost.retain(|p| *p < keep);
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

    pub fn set_owner(&mut self, n: Node, owner: Owner) {
        self.nodes.get_mut(&n).expect("it is there").owner = owner;
        self.journal(n, Change::Owner(owner));
        if let Some(b) = &mut self.btrfs {
            b.mode_changed(n);
        }
    }

    pub fn unlink(&mut self, (d, name): (Node, &str), directory: bool, now: i64) -> Result<Node, Error> {
        self.directory(d).ok_or("ENOTDIR")?;
        let n = self.entry(d, name).ok_or("ENOENT")?.1;
        let name = &self.stored_name(d, name)[..];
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
        let from = (from.0, &self.stored_name(from.0, from.1)[..]);
        let taken = (to.0, &self.stored_name(to.0, to.1)[..]);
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
            self.step_action(BackgroundOp::Send(n));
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

    /// Somebody who had it open has closed it, whether for writing or not.
    pub fn sends_if_cut(&mut self, n: Node) {
        if self.ext4.as_mut().and_then(|e| e.kept.get_mut(&n)).is_some_and(|k| std::mem::take(&mut k.cut)) {
            self.step_action(BackgroundOp::Send(n));
        }
    }

    /// Nobody has it open: it goes, if it has no name either.
    pub fn release_inode(&mut self, n: Node) {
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
                self.release_inode(s);
            }
        }
    }

    // The way to the disk.
}
