//! Android's `ZipFile`, whose part in C opens a file, reads its directory from the end and then its entries as Java asks for
//! them. Files that are open are shared by all that have the same path and the same time of change.

use super::files::{label, Code};
use super::sys::Sys as Asks;
use crate::guest::{stop, Bytes, Request};
use crate::jvm::android::Next;
use crate::jvm::link::{call, SPECIAL, VIRTUAL};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Trouble, Ty};
use crate::zip::inflate::{adler, crc};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use Ins::{Sys, ZipFiles, *};

const WRONG: &str = "java/util/zip/ZipException";
const TEXT: &str = "Ljava/lang/String;";
/// How long these are without what may follow them: what ends a file, what begins an entry, one of the directory.
const END: usize = 22;
const LOCAL: usize = 30;
const CENTRAL: usize = 46;
/// What a path may have with its last 0.
const LONGEST: usize = 4096;
/// Java's numbers of what an entry has as bytes.
const NAME: i64 = 0;
const EXTRA: i64 = 1;
const COMMENT: i64 = 2;

/// Files and entries that are open, by the numbers that Java has of them.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Zips {
    last: i64,
    files: BTreeMap<i64, File>,
    entries: BTreeMap<i64, Entry>,
}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct File {
    path: Vec<u8>,
    changed: i64,
    /// How many have it open; 0 until its directory has been read.
    users: u32,
    number: i64,
    size: i64,
    begins_with_entry: bool,
    comment: Option<Vec<u8>>,
    /// The directory, where it stands in the file, and where in that the first entry would.
    directory: Vec<u8>,
    at: i64,
    first: i64,
    /// Where each entry is in the directory, and the numbers of them in the order of their names.
    places: Vec<u32>,
    by_name: Vec<u32>,
    message: Option<String>,
    /// The entry that was given back last: it is kept for who wants it again.
    spare: i64,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Entry {
    name: Vec<u8>,
    extra: Vec<u8>,
    comment: Vec<u8>,
    time: i64,
    crc: i64,
    flag: i64,
    size: i64,
    /// 0 if it isn't compressed.
    packed: i64,
    /// Where its bytes are, or its own header if that hasn't been read yet.
    at: i64,
    is_of_header: bool,
}

/// What each needs on the stack, the last on top. What fails leaves its message with the file.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Files {
    /// A path's bytes, a time: the file with these that is open already, now with one user more, or 0. -1: too long a path.
    Shared,
    /// A path's bytes, a time, the file's number with the system, its size, its first bytes: a file that isn't shared yet.
    New,
    /// File, the last bytes of it: where its directory is and how long that is. Instead of that length: -1 if there is no end
    /// in these bytes, -2 if it can't be right.
    Ends,
    /// File, the bytes of the directory: is it right?
    Directory,
    /// File: nothing. It goes.
    Forget,
    /// File: the system's number of it if that was the last user, or -1.
    Close,
    /// File.
    Total,
    Begins,
    Number,
    Message,
    Comment,
    /// File: how many names there are in `META-INF/`. And with an index: that name.
    Settings,
    Setting,
    /// File, a name's bytes, whether it may have a slash behind it: an entry, or 0.
    Find,
    /// File, an index: an entry, or 0.
    Entry,
    /// File, entry: nothing.
    Free,
    /// Entry.
    Time,
    Sum,
    Packed,
    Size,
    Method,
    Flag,
    /// Entry, which: bytes, or null.
    Bytes,
    /// File, entry, from where in it, how many: how many there may be, or -1.
    Checks,
    /// Entry: where its header is in the file, or -1 if that has been read.
    Header,
    /// File, entry, the bytes of its header: was it one?
    Begun,
    /// File, entry, from where in it, how many: where that is in the file, or -1.
    Place,
    /// File: nothing. Its bytes couldn't be read.
    Unread,
    /// A sum, an array and an index, or 0 and an address, how many: the sum with these.
    Crc,
    Adler,
}

fn short(b: &[u8], at: usize) -> usize {
    u16::from_le_bytes([b[at], b[at + 1]]) as usize
}

fn int(b: &[u8], at: usize) -> i64 {
    u32::from_le_bytes(b[at..at + 4].try_into().expect("four")) as i64
}

impl Files {
    fn operands(self) -> usize {
        match self {
            Files::New => 5,
            Files::Checks | Files::Place | Files::Crc | Files::Adler => 4,
            Files::Find | Files::Begun => 3,
            Files::Shared
            | Files::Ends
            | Files::Directory
            | Files::Setting
            | Files::Entry
            | Files::Free
            | Files::Bytes => 2,
            _ => 1,
        }
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        let o = &slots[slots.len() - self.operands()..];
        Ok(Request::Peek(match self {
            Files::Shared | Files::New => jvm.whole(o[0])?,
            Files::Ends | Files::Directory | Files::Find => jvm.whole(o[1])?,
            Files::Begun => jvm.whole(o[2])?,
            Files::Crc | Files::Adler if o[3] > 0 => {
                Bytes::At { from: jvm.bytes_at(o[1], o[2], o[3])?, count: o[3] as u32 }
            }
            _ => return Ok(Request::Own),
        }))
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, input: Vec<u8>) -> Result<Next, Trouble> {
        let o = slots.split_off(slots.len() - self.operands());
        let zips = &mut jvm.zips;
        let gone =
            || crate::guest::Stop(format!("{self:?} of a zip file or an entry of one that isn't open on Android"));
        let mut next = || {
            zips.last += 1;
            zips.last
        };
        let answer = match self {
            Files::Crc => crc(o[0] as u32, &input) as i32 as i64,
            Files::Adler => adler(o[0] as u32, &input) as i32 as i64,
            Files::Shared if input.len() >= LONGEST => -1,
            Files::Shared => {
                let is = |f: &File| f.users > 0 && f.path == input && (f.changed == o[1] || f.changed == 0);
                match zips.files.iter_mut().rev().find(|f| is(f.1)) {
                    Some((n, f)) => {
                        f.users += 1;
                        *n
                    }
                    None => 0,
                }
            }
            Files::New => {
                let n = next();
                let (changed, number, size, begins_with_entry) = (o[1], o[2], o[3], o[4] != 0);
                zips.files.insert(n, File { path: input, changed, number, size, begins_with_entry, ..File::default() });
                n
            }
            Files::Forget => {
                zips.files.remove(&o[0]);
                return Ok(Next::Nothing);
            }
            Files::Close => {
                let f = zips.files.get_mut(&o[0]).ok_or_else(gone)?;
                f.users -= 1;
                if f.users == 0 {
                    let f = zips.files.remove(&o[0]).expect("it was there");
                    zips.entries.remove(&f.spare);
                    f.number
                } else {
                    -1
                }
            }
            Files::Find | Files::Entry => {
                let f = zips.files.get_mut(&o[0]).ok_or_else(gone)?;
                let spare = zips.entries.get(&f.spare);
                let found = match self {
                    Files::Find => match f.finds(&input, o[2] != 0) {
                        // The spare one is known where its bytes are.
                        Some(at) if spare.is_some_and(|s| s.name == name_at(&f.directory, f.places[at] as usize)) => {
                            slots.push(std::mem::take(&mut f.spare));
                            return Ok(Next::Nothing);
                        }
                        found => found,
                    },
                    _ => usize::try_from(o[1]).ok().filter(|i| *i < f.places.len()),
                };
                match found.map(|i| f.entry(i)) {
                    Some(e) => {
                        zips.last += 1;
                        zips.entries.insert(zips.last, e);
                        zips.last
                    }
                    None => 0,
                }
            }
            Files::Free => {
                let f = zips.files.get_mut(&o[0]).ok_or_else(gone)?;
                zips.entries.remove(&std::mem::replace(&mut f.spare, o[1]));
                return Ok(Next::Nothing);
            }
            Files::Time | Files::Sum | Files::Packed | Files::Size | Files::Method | Files::Flag | Files::Header => {
                let e = zips.entries.get(&o[0]).ok_or_else(gone)?;
                match self {
                    Files::Time => e.time,
                    Files::Sum => e.crc,
                    Files::Packed => e.in_file(),
                    Files::Size => e.size,
                    Files::Method => 8 * (e.packed != 0) as i64,
                    Files::Flag => e.flag,
                    _ if e.is_of_header => e.at,
                    _ => -1,
                }
            }
            Files::Checks | Files::Begun | Files::Place => {
                let f = zips.files.get_mut(&o[0]).ok_or_else(gone)?;
                let e = zips.entries.get_mut(&o[1]).ok_or_else(gone)?;
                let (answer, says) = match self {
                    Files::Checks if o[2] < 0 || o[2] >= e.in_file() => {
                        (-1, Some("ZIP_Read: specified offset out of range"))
                    }
                    Files::Checks => (o[3].clamp(0, e.in_file() - o[2]), None),
                    Files::Begun if input.starts_with(b"PK\x03\x04") => {
                        e.at += (LOCAL + short(&input, 26) + short(&input, 28)) as i64;
                        e.is_of_header = false;
                        (1, None)
                    }
                    Files::Begun => (0, Some("invalid LOC header (bad signature)")),
                    _ if e.at + o[2] + o[3] > f.size => (-1, Some("ZIP_Read: corrupt zip file: invalid entry size")),
                    _ => (e.at + o[2], None),
                };
                f.message = says.map(String::from);
                answer
            }
            Files::Bytes => {
                let e = zips.entries.get(&o[0]).ok_or_else(gone)?;
                let bytes = match o[1] {
                    NAME => &e.name[..],
                    EXTRA => &e.extra,
                    // C's: up to the first 0.
                    COMMENT => e.comment.split(|b| *b == 0).next().expect("always one"),
                    _ => &[],
                };
                let bytes = Some(bytes.to_vec()).filter(|b| !b.is_empty());
                return jvm.hands_bytes(slots, bytes);
            }
            _ => {
                let f = zips.files.get_mut(&o[0]).ok_or_else(gone)?;
                match self {
                    Files::Ends => {
                        let (at, count) = f.ends(&input)?;
                        slots.push(at);
                        count
                    }
                    Files::Directory => {
                        let wrong = f.reads(input).err();
                        f.message = wrong.map(String::from);
                        f.users = wrong.is_none() as u32;
                        wrong.is_none() as i64
                    }
                    Files::Total => f.places.len() as i64,
                    Files::Begins => f.begins_with_entry as i64,
                    Files::Number => f.number,
                    Files::Settings => f.settings().count() as i64,
                    Files::Unread => {
                        f.message = Some("ZIP_Read: error reading zip file".into());
                        return Ok(Next::Nothing);
                    }
                    Files::Comment => {
                        let comment = f.comment.clone();
                        return jvm.hands_bytes(slots, comment);
                    }
                    _ => {
                        let text = match self {
                            Files::Setting => {
                                f.settings().nth(o[1] as usize).map(|n| String::from_utf8_lossy(n).into())
                            }
                            _ => f.message.clone(),
                        };
                        let Some(text) = text else {
                            slots.push(0);
                            return Ok(Next::Nothing);
                        };
                        let (at, bytes) = jvm.android_text_of(&text)?;
                        slots.push(at);
                        return Ok(Next::Fill(at, bytes));
                    }
                }
            }
        };
        slots.push(answer);
        Ok(Next::Nothing)
    }
}

fn name_at(directory: &[u8], at: usize) -> &[u8] {
    &directory[at + CENTRAL..][..short(directory, at + 28)]
}

impl Entry {
    /// How many bytes it has in the file.
    fn in_file(&self) -> i64 {
        if self.packed != 0 {
            self.packed
        } else {
            self.size
        }
    }
}

impl File {
    /// Looks for its end in its last bytes: where the directory is, and how long.
    fn ends(&mut self, last: &[u8]) -> Result<(i64, i64), Trouble> {
        let is = |i: &usize| last[*i..].starts_with(b"PK\x05\x06");
        let all = || (0..(last.len() + 1).saturating_sub(END)).rev().filter(is);
        let Some(at) = all().find(|i| i + END + short(last, i + 20) == last.len()) else {
            if all().next().is_some() {
                // The C code looks there whether a directory and an entry are where these bytes say.
                stop("a zip file on Android with something behind its end")?;
            }
            return Ok((0, -1));
        };
        let comment = &last[at + END..];
        self.comment = Some(comment.to_vec()).filter(|c| !c.is_empty());
        let end = self.size - (last.len() - at) as i64;
        let (count, size, first) = (short(last, at + 10), int(last, at + 12), int(last, at + 16));
        if count == 0xffff || size == 0xffff_ffff || first == 0xffff_ffff {
            stop("a zip file of the longer format (Zip64) on Android")?;
        }
        let (at, says) = (end - size, |text: &str| Some(text.into()));
        (self.at, self.first) = (at, at - first);
        self.message = match () {
            // Nothing but an end.
            _ if end == 0 => return Ok((0, 0)),
            _ if at < 0 => says("invalid END header (bad central directory size)"),
            _ if at < first => says("invalid END header (bad central directory offset)"),
            _ => return Ok((at, size)),
        };
        Ok((0, -2))
    }

    fn reads(&mut self, directory: Vec<u8>) -> Result<(), &'static str> {
        let (d, mut at) = (&directory, 0);
        let mut names = BTreeMap::new();
        while at + CENTRAL <= d.len() {
            let name = short(d, at + 28);
            if !d[at..].starts_with(b"PK\x01\x02") {
                return Err("invalid CEN header (bad signature)");
            }
            if d[at + 8] & 1 != 0 {
                return Err("invalid CEN header (encrypted entry)");
            }
            if ![0, 8].contains(&short(d, at + 10)) {
                return Err("invalid CEN header (bad compression method)");
            }
            if at + CENTRAL + name > d.len() {
                return Err("invalid CEN header (bad header size)");
            }
            if name_at(d, at).contains(&0) {
                return Err("invalid CEN header (invalid entry name)");
            }
            if names.insert(name_at(d, at), self.places.len() as u32).is_some() {
                return Err("invalid CEN header (duplicate entry)");
            }
            self.places.push(at as u32);
            at += CENTRAL + name + short(d, at + 30) + short(d, at + 32);
        }
        if at != d.len() {
            return Err("invalid CEN header (bad header size)");
        }
        self.by_name = names.into_values().collect();
        self.directory = directory;
        Ok(())
    }

    fn finds(&self, name: &[u8], may_be_directory: bool) -> Option<usize> {
        let find = |name: &[u8]| {
            let of = |i: &u32| name_at(&self.directory, self.places[*i as usize] as usize);
            self.by_name.binary_search_by(|i| of(i).cmp(name)).ok().map(|n| self.by_name[n] as usize)
        };
        let slashed = may_be_directory && !name.ends_with(b"/");
        find(name).or_else(|| slashed.then(|| find(&[name, b"/"].concat()))?)
    }

    fn entry(&self, index: usize) -> Entry {
        let (d, at) = (&self.directory, self.places[index] as usize);
        let extra = at + CENTRAL + short(d, at + 28);
        let comment = extra + short(d, at + 30);
        Entry {
            name: name_at(d, at).to_vec(),
            extra: d[extra..comment].to_vec(),
            comment: d[comment..comment + short(d, at + 32)].to_vec(),
            time: int(d, at + 12),
            crc: int(d, at + 16),
            flag: short(d, at + 8) as i64,
            size: int(d, at + 24),
            packed: if short(d, at + 10) == 0 { 0 } else { int(d, at + 20) },
            at: self.first + int(d, at + 42),
            is_of_header: true,
        }
    }

    fn settings(&self) -> impl Iterator<Item = &[u8]> {
        self.places.iter().map(|p| name_at(&self.directory, *p as usize)).filter(|n| n.starts_with(b"META-INF/"))
    }
}

impl Jvm {
    /// A new array of them, or null.
    pub(super) fn hands_bytes(&mut self, slots: &mut Slots, bytes: Option<Vec<u8>>) -> Result<Next, Trouble> {
        let Some(bytes) = bytes else {
            slots.push(0);
            return Ok(Next::Nothing);
        };
        let class = self.class_names["[B"];
        let at = self.make_array(class, bytes.len() as u32);
        slots.push(at);
        Ok(Next::Store(at as u64 + self.first(Element::Byte), bytes))
    }

    /// Reads all of it or fails: the system's number of a file, an array, from where in it, how many, from where in the
    /// file. 0 if it could.
    fn reads_all_of(&mut self) -> Ins {
        let name = "reading a part of a file on Android";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let again = Const(-crate::disk::system::number_of("EINTR"));
        let mut code = Code::new(&[]);
        code.mark(0).add(&[Local(3), If(self::If::Gt, label(1)), Const(0), ReturnValue]).mark(1);
        code.add(&[Local(0), Local(1), Local(2), Local(3), Local(4), Sys(Asks::Read { at: true }), SetLocal(6)]);
        code.add(&[Local(6), again, IfTwo(self::If::Eq, label(0)), Local(6), If(self::If::Gt, label(2))]);
        code.add(&[Const(-1), ReturnValue]).mark(2);
        code.add(&[Local(2), Local(6), Do(Ty::Int, self::Do::Add), SetLocal(2)]);
        code.add(&[Local(3), Local(6), Do(Ty::Int, self::Do::Sub), SetLocal(3)]);
        code.add(&[LocalWide(4), Local(6), Convert(Ty::Int, Ty::Long)]);
        code.add(&[Do(Ty::Long, self::Do::Add), SetLocalWide(4), Goto(label(0))]);
        Call(self.made(name, 6, 7, code.end()))
    }

    /// Throws what the file in this local says of itself, or this text.
    fn throws_of_zip(&mut self, otherwise: &str) -> Ins {
        let name = format!("what Android throws of a zip file, or {otherwise}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let mut code = Code::new(&[Local(0), ZipFiles(Files::Message), SetLocal(1), Local(1)]);
        code.add(&[If(self::If::Ne, label(0)), self.refer(Ref::Text(otherwise.into())), SetLocal(1)]).mark(0);
        code.add(&[self.refer(Ref::New(WRONG.into())), Dup(1, 0), Local(1)]);
        code.add(&[self.refer(call(SPECIAL, WRONG, &format!("<init>({TEXT})V"))), Throw]);
        Call(self.made(&name, 1, 2, code.end()))
    }

    pub(super) fn art_zip(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (name, takes) = method.split_once('(')?;
        // Java's own methods by the same names take no number of a file first.
        if class.ends_with("ZipFile") && name != "open" && !takes.starts_with('J') {
            return None;
        }
        // What a file or an entry is asked for, by its number in local 0.
        let about = |what: Files| vec![Local(0), ZipFiles(what), ReturnValue];
        let long = |what: Files| vec![Local(0), ZipFiles(what), Const(0), ReturnWide];
        self.refer(Ref::NewArray("[B".into()));
        Some(match (class, name) {
            ("java/util/zip/ZipFile", "open") => self.opens_zip(),
            ("java/util/zip/ZipFile", "close") => {
                let mut code = Code::new(&[Local(0), ZipFiles(Files::Close), SetLocal(1), Local(1)]);
                code.add(&[If(self::If::Lt, label(0)), Local(1), Sys(Asks::Close), Pop(1)]).mark(0).add(&[Return]).end()
            }
            ("java/util/zip/ZipFile", "getTotal") => about(Files::Total),
            ("java/util/zip/ZipFile", "startsWithLOC") => about(Files::Begins),
            ("java/util/zip/ZipFile", "getFileDescriptor") => about(Files::Number),
            ("java/util/zip/ZipFile", "getCommentBytes") => about(Files::Comment),
            ("java/util/zip/ZipFile", "getZipMessage") => about(Files::Message),
            ("java/util/zip/ZipFile", "getEntryMethod") => about(Files::Method),
            ("java/util/zip/ZipFile", "getEntryFlag") => about(Files::Flag),
            ("java/util/zip/ZipFile", "getEntryTime") => long(Files::Time),
            ("java/util/zip/ZipFile", "getEntryCrc") => long(Files::Sum),
            ("java/util/zip/ZipFile", "getEntryCSize") => long(Files::Packed),
            ("java/util/zip/ZipFile", "getEntrySize") => long(Files::Size),
            ("java/util/zip/ZipFile", "getEntryBytes") => {
                vec![Local(0), Local(2), ZipFiles(Files::Bytes), ReturnValue]
            }
            ("java/util/zip/ZipFile", "getEntry") => {
                vec![Local(0), Local(2), Local(3), ZipFiles(Files::Find), Const(0), ReturnWide]
            }
            ("java/util/zip/ZipFile", "getNextEntry") => {
                vec![Local(0), Local(2), ZipFiles(Files::Entry), Const(0), ReturnWide]
            }
            ("java/util/zip/ZipFile", "freeEntry") => vec![Local(0), Local(2), ZipFiles(Files::Free), Return],
            ("java/util/zip/ZipFile", "read") => self.reads_zip(),
            ("java/util/jar/JarFile", "getMetaInfEntryNames") => {
                let number = self.get("java/util/zip/ZipFile", "jzfile", "J");
                let closed = self.thrower("java/lang/IllegalStateException", Some("zip file closed".into()));
                let array = self.refer(Ref::NewArray("[Ljava/lang/String;".into()));
                let mut code = Code::new(&[Local(0), number, Pop(1), SetLocal(1), Local(1)]);
                code.add(&[If(self::If::Ne, label(0)), Call(closed)]).mark(0);
                code.add(&[Local(1), ZipFiles(Files::Settings), SetLocal(2), Local(2), If(self::If::Ne, label(1))]);
                code.add(&[Const(0), ReturnValue]).mark(1).add(&[Local(2), array, SetLocal(3), Const(0), SetLocal(4)]);
                code.mark(2).add(&[Local(4), Local(2), IfTwo(self::If::Ge, label(3)), Local(3), Local(4)]);
                code.add(&[Local(1), Local(4), ZipFiles(Files::Setting), PutElement(Element::Reference), Inc(4, 1)]);
                code.add(&[Goto(label(2))]).mark(3).add(&[Local(3), ReturnValue]).end()
            }
            ("java/util/zip/CRC32" | "java/util/zip/Adler32", "updateBytes" | "updateByteBuffer") => {
                let sum = if class.ends_with("CRC32") { Files::Crc } else { Files::Adler };
                if name == "updateBytes" {
                    vec![Local(0), Local(1), Local(2), Local(3), ZipFiles(sum), ReturnValue]
                } else {
                    let mut code = Code::new(&[Local(1), If(self::If::Ne, label(0)), Local(0), ReturnValue]);
                    code.mark(0);
                    code.add(&[Local(0), Const(0), LocalWide(1), Local(3), Convert(Ty::Int, Ty::Long)]);
                    code.add(&[Do(Ty::Long, self::Do::Add), Pop(1), Local(4), ZipFiles(sum), ReturnValue]).end()
                }
            }
            ("java/util/zip/Inflater", "inflateBytes") => self.inflates(),
            ("java/util/zip/Deflater", "deflateBytes") => self.deflates(),
            _ => return None,
        })
    }

    /// Path, mode, when it was changed, whether to map it.
    fn opens_zip(&mut self) -> Vec<Ins> {
        let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
        let array = self.refer(Ref::NewArray("[B".into()));
        let (reads, not_found) = (self.reads_all_of(), self.throw_not_found());
        let init = self.refer(call(SPECIAL, WRONG, &format!("<init>({TEXT})V")));
        let (new, throws) = (self.refer(Ref::New(WRONG.into())), self.throws_of_zip("error in opening zip file"));
        let mut says = |code: &mut Code, text: &str| {
            code.add(&[new, Dup(1, 0), self.refer(Ref::Text(text.into())), init, Throw]);
        };
        // Its bytes 5, its number 6, its size 7, an array 8, what is read 9, the file 10, where the directory is 11.
        let mut code = Code::new(&[Local(0), bytes, SetLocal(5), Local(5), Local(2), ZipFiles(Files::Shared)]);
        code.add(&[SetLocal(10), Local(10), If(self::If::Eq, label(1)), Local(10), If(self::If::Gt, label(0))]);
        says(&mut code, "zip file name too long");
        code.mark(0).add(&[Local(10), Const(0), ReturnWide]).mark(1);
        code.add(&[Local(5), Const(0), Const(0), Sys(Asks::Open), SetLocal(6), Local(6), If(self::If::Ge, label(2))]);
        code.add(&[Local(6), Local(0), Call(not_found)]).mark(2);
        code.add(&[Const(4), array, SetLocal(8), Local(6), Local(8), Const(0), Const(4), Const(0), Const(0), reads]);
        code.add(&[Pop(1), Local(6), Const(0), Const(2), Sys(Asks::Seek), SetLocal(7)]);
        code.add(&[Local(7), If(self::If::Gt, label(3)), Local(6), Sys(Asks::Close), Pop(1)]);
        says(&mut code, "zip file is empty");
        code.mark(3).add(&[Local(5), Local(2), Local(6), Local(7)]);
        // Does it begin with an entry?
        let first = |i: i64, is: i64, no: u32| {
            [Local(8), Const(i), GetElement(Element::Byte), Const(is), IfTwo(self::If::Ne, label(no))]
        };
        for (i, is) in (0..).zip([0x50, 0x4b, 3, 4]) {
            code.add(&first(i, is, 4));
        }
        code.add(&[Const(1), Goto(label(5))]).mark(4).add(&[Const(0)]).mark(5);
        code.add(&[ZipFiles(Files::New), SetLocal(10), Const(128), SetLocal(9)]).mark(6);
        // Simple: if its end isn't in its last 128 bytes, all that could hold it at once, and not 128 more each time.
        code.add(&[Local(9), Local(7), IfTwo(self::If::Le, label(7)), Local(7), SetLocal(9)]).mark(7);
        code.add(&[Local(9), array, SetLocal(8), Local(6), Local(8), Const(0), Local(9)]);
        code.add(&[Local(7), Local(9), Do(Ty::Int, self::Do::Sub), Convert(Ty::Int, Ty::Long), reads]);
        code.add(&[If(self::If::Ne, label(9)), Local(10), Local(8), ZipFiles(Files::Ends), SetLocal(8), SetLocal(11)]);
        code.add(&[Local(8), If(self::If::Ge, label(8)), Local(8), Const(-2), IfTwo(self::If::Eq, label(9))]);
        code.add(&[Local(9), Const(128), IfTwo(self::If::Ne, label(9))]);
        code.add(&[Const((END + 0xffff) as i64), SetLocal(9), Goto(label(6))]).mark(8);
        // Android maps this part of the file: what is written there later would show in the directory.
        code.add(&[Local(8), SetLocal(9), Local(9), array, SetLocal(8)]);
        code.add(&[Local(6), Local(8), Const(0), Local(9), Local(11), Const(0), reads, If(self::If::Ne, label(9))]);
        code.add(&[Local(10), Local(8), ZipFiles(Files::Directory), If(self::If::Eq, label(9))]);
        code.add(&[Local(10), Const(0), ReturnWide]).mark(9);
        code.add(&[Local(6), Sys(Asks::Close), Pop(1), Local(10), throws]).end()
    }

    /// File 0, entry 2, from where 4, an array 6, from where in it 7, how many 8.
    fn reads_zip(&mut self) -> Vec<Ins> {
        let array = self.refer(Ref::NewArray("[B".into()));
        let (reads, throws) = (self.reads_all_of(), self.throws_of_zip("Error reading ZIP file"));
        let outside = self.thrower_of_part();
        let mut code = Code::new(&[Local(7), If(self::If::Lt, label(0)), Local(8), If(self::If::Lt, label(0))]);
        code.add(&[Local(6), Length, Local(7), Do(Ty::Int, self::Do::Sub), Local(8), IfTwo(self::If::Ge, label(1))]);
        code.mark(0).add(&[Local(8), Local(7), Local(6), Length, outside]).mark(1);
        code.add(&[Local(0), Local(2), Local(4), Local(8), ZipFiles(Files::Checks), SetLocal(8)]);
        code.add(&[Local(8), If(self::If::Lt, label(9)), Local(8), If(self::If::Ne, label(2)), Const(0), ReturnValue]);
        code.mark(2).add(&[Local(2), ZipFiles(Files::Header), SetLocal(9), Local(9), If(self::If::Lt, label(3))]);
        code.add(&[Const(LOCAL as i64), array, SetLocal(10), Local(0), ZipFiles(Files::Number), Local(10)]);
        code.add(&[Const(0), Const(LOCAL as i64), Local(9), Const(0), reads, If(self::If::Ne, label(8))]);
        code.add(&[Local(0), Local(2), Local(10), ZipFiles(Files::Begun), If(self::If::Eq, label(9))]).mark(3);
        code.add(&[Local(0), Local(2), Local(4), Local(8), ZipFiles(Files::Place), SetLocal(9)]);
        code.add(&[Local(9), If(self::If::Lt, label(9)), Local(0), ZipFiles(Files::Number), Local(6), Local(7)]);
        code.add(&[Local(8), Local(9), Const(0), reads, If(self::If::Ne, label(8)), Local(8), ReturnValue]);
        code.mark(8).add(&[Local(0), ZipFiles(Files::Unread)]).mark(9).add(&[Local(0), throws]).end()
    }

    /// Of a part of an array that isn't there: how many, from where, how long the array is.
    fn thrower_of_part(&mut self) -> Ins {
        const OUTSIDE: &str = "java/lang/ArrayIndexOutOfBoundsException";
        const MAKER: &str = "java/lang/StringBuilder";
        let add = |d: &str| call(VIRTUAL, MAKER, &format!("append({d})Ljava/lang/StringBuilder;"));
        let (text, number) = (self.refer(add(TEXT)), self.refer(add("I")));
        let mut code = vec![self.refer(Ref::New(OUTSIDE.into())), Dup(1, 0), self.refer(Ref::New(MAKER.into()))];
        code.extend([Dup(1, 0), self.refer(call(SPECIAL, MAKER, "<init>()V"))]);
        for (i, says) in (0..).zip(["len: ", ", off: ", " are not valid for array sized "]) {
            code.extend([self.refer(Ref::Text(says.into())), text, Local(i), number]);
        }
        code.extend([self.refer(Ref::Text("\n".into())), text]);
        code.push(self.refer(call(VIRTUAL, MAKER, &format!("toString(){TEXT}"))));
        code.extend([self.refer(call(SPECIAL, OUTSIDE, &format!("<init>({TEXT})V"))), Throw]);
        Call(self.made("what Android throws of a part of an array for a zip file", 3, 3, code))
    }

    /// Keeps in the object in local 0 that so many of its input are used: as in this local.
    fn used_up(&mut self, class: &str, code: &mut Code, took: u16) {
        for (field, how) in [("off", self::Do::Add), ("len", self::Do::Sub)] {
            let (get, put) = (self.get(class, field, "I"), self.put(class, field, "I"));
            code.add(&[Local(0), Local(0), get, Local(took), Do(Ty::Int, how), put]);
        }
    }

    /// The object, a stream of zlib's 1, an array 3, from where in it 4, how many 5.
    fn inflates(&mut self) -> Vec<Ins> {
        const CLASS: &str = "java/util/zip/Inflater";
        const DATA: &str = "java/util/zip/DataFormatException";
        let (buf, off, len) = (self.get(CLASS, "buf", "[B"), self.get(CLASS, "off", "I"), self.get(CLASS, "len", "I"));
        let mut code =
            Code::new(&[Local(1), Local(0), buf, Local(0), off, Local(0), len, Local(3), Local(4), Local(5)]);
        code.add(&[Ins::Zip(super::zip::Zip::Inflate), SetLocal(8), SetLocal(7), SetLocal(6)]);
        code.add(&[Local(8), Const(-1), IfTwo(self::If::Ne, label(0)), self.refer(Ref::New(DATA.into())), Dup(1, 0)]);
        code.add(&[Local(1), ZipMessage, self.refer(call(SPECIAL, DATA, &format!("<init>({TEXT})V"))), Throw]).mark(0);
        self.used_up(CLASS, &mut code, 6);
        // At its end, or waiting for a dictionary.
        for (i, (bit, field)) in (1..).zip([(62, "finished"), (63, "needDict")]) {
            code.add(&[Local(8), Const(0), Const(bit), Do(Ty::Long, self::Do::Ushr), Convert(Ty::Long, Ty::Int)]);
            code.add(&[Const(1), IfTwo(self::If::Ne, label(i))]);
            code.add(&[Local(0), Const(1), self.put(CLASS, field, "Z")]).mark(i);
        }
        code.add(&[Local(7), ReturnValue]).end()
    }

    /// The same, and how much is to be written at once 6.
    fn deflates(&mut self) -> Vec<Ins> {
        const CLASS: &str = "java/util/zip/Deflater";
        let fields = [("buf", "[B"), ("off", "I"), ("len", "I"), ("setParams", "Z"), ("finish", "Z")];
        let [buf, off, len, sets, finish] = fields.map(|(f, d)| self.get(CLASS, f, d));
        let (level, strategy) = (self.get(CLASS, "level", "I"), self.get(CLASS, "strategy", "I"));
        let failed = Call(self.thrower("java/lang/InternalError", Some("stream error".into())));
        let unset = self.put(CLASS, "setParams", "Z");
        let mut code = Code::new(&[Const(0), SetLocal(7), Local(0), sets, If(self::If::Eq, label(0))]);
        // As Java 17 has them in one number: whether they are to be set, the strategy, the level.
        code.add(&[Local(0), level, Const(3), Do(Ty::Int, self::Do::Shl), Local(0), strategy, Const(1)]);
        code.add(&[Do(Ty::Int, self::Do::Shl), Do(Ty::Int, self::Do::Or), Const(1), Do(Ty::Int, self::Do::Or)]);
        code.add(&[SetLocal(7), Goto(label(1))]).mark(0);
        code.add(&[Local(0), finish, If(self::If::Eq, label(1)), Const(4), SetLocal(6)]).mark(1);
        code.add(&[Local(1), Local(0), buf, Local(0), off, Local(0), len, Local(3), Local(4), Local(5), Local(6)]);
        code.add(&[Local(7), Ins::Zip(super::zip::Zip::Deflate), SetLocal(8), Local(8), Const(-1)]);
        code.add(&[IfTwo(self::If::Ne, label(2)), failed]).mark(2);
        code.add(&[Local(7), If(self::If::Eq, label(3)), Local(0), Const(0), unset]).mark(3);
        let low = [Const(0x7fff_ffff), Const(0), Do(Ty::Long, self::Do::And), Convert(Ty::Long, Ty::Int)];
        code.add(&[Local(8), Const(0)]).add(&low).add(&[SetLocal(9)]);
        code.add(&[Local(8), Const(0), Const(31), Do(Ty::Long, self::Do::Ushr)]).add(&low).add(&[SetLocal(10)]);
        self.used_up(CLASS, &mut code, 9);
        code.add(&[Local(8), Const(0), Const(62), Do(Ty::Long, self::Do::Ushr), Convert(Ty::Long, Ty::Int)]);
        code.add(&[Const(1), IfTwo(self::If::Ne, label(4)), Local(0), Const(1)]);
        code.add(&[self.put(CLASS, "finished", "Z")]).mark(4).add(&[Local(10), ReturnValue]).end()
    }
}
