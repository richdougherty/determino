//! The JDK's class files, read where they are: `lib/modules` of a JDK on this computer; and with them the few files
//! outside it that its classes read, `conf` and the time zones. A class is there under its own name, and any file of a
//! module also as `modules/MODULE/NAME`. They are input, like a disk that never changes, so all copies of a world share
//! them; a written world has the file's name and a check on it, not its contents, and reads back only on a
//! computer with the same JDK: where it was, or as JAVA_HOME.
//!
//! The format is worked out from what the JDK's own reader does (libjimage): a header of seven numbers, two tables,
//! the attributes of each resource, texts, then the resources. `jlink --compress` packs each with zlib, behind a header
//! of its own; such a file is unpacked when it is first asked for.

use crate::android;
use crate::zip::inflate::Inflate;
use determino_dex::Dex;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex, OnceLock};

#[derive(Clone, Serialize, Deserialize)]
#[serde(try_from = "Name", into = "Name")]
pub struct Image(Arc<Inner>);

struct Inner {
    name: Name,
    bytes: Vec<u8>,
    /// How many of the bytes are those of `lib/modules`; the files outside it follow.
    size: usize,
    /// Where each is in the bytes, and its size.
    files: BTreeMap<String, (usize, usize)>,
    /// By where it begins in the bytes, of each that is compressed: how many bytes that takes, and what it is.
    packed: BTreeMap<usize, (usize, OnceLock<Vec<u8>>)>,
    /// By where it begins in the bytes: the module of each file that no other module has under the same name.
    modules: BTreeMap<usize, u16>,
    names: Vec<String>,
    /// Of Android's: those that its classes are in.
    dexes: Vec<Dex>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Name {
    path: String,
    check: u64,
}

/// Read once by this program, however many worlds are made or read back.
static OPEN: Mutex<Vec<Image>> = Mutex::new(Vec::new());

/// A class that only a JDK for Windows has.
pub const WINDOWS: &str = "java/io/WinNTFileSystem.class";

/// The same build of a JDK is the same wherever it is installed.
impl PartialEq for Image {
    fn eq(&self, o: &Self) -> bool {
        Arc::ptr_eq(&self.0, &o.0) || self.0.name.check == o.0.name.check
    }
}
impl Eq for Image {}

impl std::fmt::Debug for Image {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        self.0.name.fmt(f)
    }
}

impl From<Image> for Name {
    fn from(i: Image) -> Name {
        i.0.name.clone()
    }
}

impl TryFrom<Name> for Image {
    type Error = String;
    fn try_from(n: Name) -> Result<Image, String> {
        let is_it = |i: &Image| i.0.name.check == n.check;
        // The same build may be installed elsewhere on this computer.
        let is_open = || OPEN.lock().ok()?.iter().find(|i| is_it(i)).cloned();
        let there = Image::open(&n.path);
        let others = || is_open().or_else(|| Image::of_this_computer().ok().filter(is_it));
        match there {
            Ok(i) if is_it(&i) => Ok(i),
            there => others().ok_or_else(|| {
                let why = there.err().unwrap_or(format!("{} is another JDK", n.path));
                format!("the saved state requires a JDK build that was not found ({why}): set JAVA_HOME to a matching JDK build")
            }),
        }
    }
}

/// The programs of a JDK that are a JVM's start.
const TOOLS: [&str; 13] = [
    "java",
    "jar",
    "jarsigner",
    "javac",
    "javadoc",
    "javap",
    "jdeprscan",
    "jdeps",
    "jimage",
    "jlink",
    "jmod",
    "keytool",
    "serialver",
];

impl Image {
    /// Of the JDK in JAVA_HOME, or else of the `java` on the path.
    pub fn of_this_computer() -> Result<Image, String> {
        let home = std::env::var("JAVA_HOME").map(std::path::PathBuf::from).or_else(|_| {
            let path = std::env::var_os("PATH").unwrap_or_default();
            let name = format!("java{}", std::env::consts::EXE_SUFFIX);
            let java = std::env::split_paths(&path).find_map(|d| d.join(&name).canonicalize().ok());
            java.and_then(|j| Some(j.parent()?.parent()?.to_path_buf()))
                .ok_or("no JDK found: set JAVA_HOME".to_string())
        })?;
        Image::of(&home)
    }

    /// Of the JDK in this directory.
    pub fn of(home: &std::path::Path) -> Result<Image, String> {
        let android = home.join(android::LIBRARY);
        let path = if android.exists() { android } else { home.join("lib/modules") };
        Image::open(&path.to_string_lossy())
    }

    pub fn open(path: &str) -> Result<Image, String> {
        let mut open = OPEN.lock().map_err(|e| e.to_string())?;
        if let Some(i) = open.iter().find(|i| i.0.name.path == path) {
            return Ok(i.clone());
        }
        if let Some(root) = path.strip_suffix(android::LIBRARY) {
            let mut i = of_android(path, android::library(std::path::Path::new(root))?);
            // What its parts keep beside Java code: time zones, what ICU knows, settings, and their own libraries.
            let parts = std::fs::read_dir(std::path::Path::new(root).join("apex")).into_iter().flatten().flatten();
            let parts = parts.map(|e| format!("apex/{}", e.file_name().to_string_lossy())).chain(["system".into()]);
            let mut parts: Vec<_> = parts.flat_map(|p| [format!("{p}/etc"), format!("{p}/lib64")]).collect();
            parts.sort();
            parts.iter().for_each(|p| i.add_from_home(std::path::Path::new(root), p));
            let i = Image(Arc::new(i));
            open.push(i.clone());
            return Ok(i);
        }
        let bytes = std::fs::read(path).map_err(|e| format!("{path}: {e}"))?;
        let mut i = read(path, bytes)?;
        if let Some(home) = std::path::Path::new(path).parent().and_then(|p| p.parent()) {
            // Such as the certificates that a JVM trusts, and what javac knows of earlier releases.
            let of_lib = std::fs::read_dir(home.join("lib")).into_iter().flatten().flatten();
            let mut of_lib: Vec<_> = of_lib.map(|e| format!("lib/{}", e.file_name().to_string_lossy())).collect();
            of_lib.sort();
            // The modules are here already; the sources are large, and the rest is a processor's code.
            let left_out = |n: &str| {
                let ends = ["modules", "src.zip", ".so", ".dylib", ".dll", ".lib", "/jexec", "/jspawnhelper"];
                n == "lib/server" || n.contains(".dSYM") || ends.iter().any(|e| n.ends_with(e))
            };
            of_lib.iter().filter(|n| !left_out(n)).for_each(|n| i.add_from_home(home, n));
            i.add_from_home(home, "release");
            i.add_from_home(home, "conf");
            // A program may start these: each is a JVM with a main class of its own.
            for tool in TOOLS {
                [format!("bin/{tool}"), format!("bin/{tool}.exe")].iter().for_each(|t| i.add_from_home(home, t));
            }
        }
        let i = i.whole();
        open.push(i.clone());
        Ok(i)
    }

    /// Of a JDK that is on no disk, as in a browser: its `lib/modules`, and which there are of its files outside that,
    /// by their paths in its directory, as `conf/security/java.security`. A world that was written with it reads back
    /// once this program has been given the same again under the same name.
    pub fn of_files(home: &str, modules: Vec<u8>, others: &BTreeMap<String, Vec<u8>>) -> Result<Image, String> {
        let path = format!("{home}/lib/modules");
        let mut i = read(&path, modules)?;
        others.iter().for_each(|(name, bytes)| i.add(name, bytes));
        let i = i.whole();
        let mut open = OPEN.lock().map_err(|e| e.to_string())?;
        if let Some(there) = open.iter().find(|o| o.0.name.path == path) {
            return if *there == i { Ok(there.clone()) } else { Err(format!("another JDK is called {home} already")) };
        }
        open.push(i.clone());
        Ok(i)
    }

    /// The directory of its JDK.
    pub fn home(&self) -> &std::path::Path {
        let below = if self.is_androids() { android::LIBRARY } else { "lib/modules" };
        let steps = below.split('/').count();
        std::path::Path::new(&self.0.name.path).ancestors().nth(steps).expect("that is under it")
    }

    /// Whether it is the class library of Android's runtime, whose classes are in DEX files.
    pub fn is_androids(&self) -> bool {
        !self.0.dexes.is_empty()
    }

    /// Of Android's: the DEX file and the class there that a class's file is the place of.
    pub fn in_dex(&self, file: &[u8]) -> Option<(&Dex, &determino_dex::Class)> {
        let place = file.strip_prefix(android::PLACE)?;
        let number = |at: usize| Some(u32::from_be_bytes(place.get(at..at + 4)?.try_into().ok()?) as usize);
        let dex = self.0.dexes.get(number(0)?)?;
        Some((dex, dex.classes.get(number(4)?)?))
    }

    /// Where a machine has its files: below `/jdk`, or those of Android at their own places.
    pub fn is_at(&self, path: &str) -> bool {
        let below = |d: &str| path.strip_prefix(d).is_some_and(|r| r.is_empty() || r.starts_with('/'));
        if self.is_androids() {
            below("/apex") || below("/system")
        } else {
            below("/jdk")
        }
    }

    /// The name here of a file at such a path.
    pub fn name_at<'a>(&self, path: &'a str) -> Option<&'a str> {
        let root = if self.is_androids() { "" } else { "/jdk" };
        path.strip_prefix(root).filter(|_| self.is_at(path)).map(|p| p.trim_matches('/'))
    }

    /// The path of one of them by its name here.
    pub fn path_of(&self, name: &str) -> String {
        format!("{}/{name}", if self.is_androids() { "" } else { "/jdk" })
    }

    /// Is there a file below this name?
    pub fn has_package(&self, name: &str) -> bool {
        let below = format!("{name}/");
        name.is_empty() || self.0.files.range(below.clone()..).next().is_some_and(|c| c.0.starts_with(&below))
    }

    /// What is in this directory of the JDK's; none if it isn't one. At the top, what a JDK has there: not the
    /// packages, which can be asked for by path all the same.
    pub fn names(&self, directory: &str) -> Option<Vec<String>> {
        if !self.has_package(directory) {
            return None;
        }
        let below = if directory.is_empty() { String::new() } else { format!("{directory}/") };
        let mut names: Vec<String> = Vec::new();
        for (path, _) in self.0.files.range(below.clone()..).take_while(|f| f.0.starts_with(&below)) {
            let name = path[below.len()..].split('/').next().unwrap_or_default();
            let is_shown = !directory.is_empty() || matches!(name, "conf" | "lib");
            if is_shown && !names.iter().any(|n| n == name) {
                names.push(name.into());
            }
        }
        Some(names)
    }

    /// The JDK's classes of this name, with its package or without: `java.util.Map` for `Map` and for `java.util.Map`.
    pub fn classes_named(&self, name: &str) -> Vec<String> {
        let end = format!("{}.class", name.replace('.', "/"));
        let is = |path: &&String| {
            path.strip_suffix(&end).is_some_and(|before| before.is_empty() || before.ends_with(['/', '$']))
        };
        self.0.files.keys().filter(is).map(|p| p[..p.len() - ".class".len()].replace('/', ".")).collect()
    }

    /// The names of all files that begin so.
    pub fn below<'a>(&'a self, begins: &'a str) -> impl Iterator<Item = &'a str> {
        self.0.files.keys().map(|k| &**k).filter(move |k| k.starts_with(begins))
    }

    /// A file of the JDK's modules, or one of those outside, by its path.
    pub fn file(&self, path: &str) -> Option<&[u8]> {
        let mut found = self.0.files.get(path);
        if let Some((module, name)) = path.strip_prefix("modules/").and_then(|p| p.split_once('/')) {
            let is = |at: &usize| self.0.modules.get(at).is_some_and(|m| self.0.names[*m as usize] == module);
            found = found.or_else(|| self.0.files.get(name).filter(|(at, _)| is(at)));
        }
        let (at, n) = *found?;
        let Some((packed, whole)) = self.0.packed.get(&at) else { return Some(&self.0.bytes[at..at + n]) };
        let unpacked = || {
            let mut out = Vec::with_capacity(n);
            Inflate::new(true).run(&self.0.bytes[at..at + packed], &mut out, n);
            out
        };
        Some(whole.get_or_init(unpacked)).filter(|w| w.len() == n).map(|w| &w[..])
    }
}

impl Inner {
    /// A file of the JDK's directory, or all in one of its directories. One that isn't there isn't here either.
    fn add_from_home(&mut self, home: &std::path::Path, path: &str) {
        let of = home.join(path);
        if let Ok(all) = std::fs::read_dir(&of) {
            let mut names: Vec<_> = all.flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect();
            names.sort();
            names.iter().for_each(|n| self.add_from_home(home, &format!("{path}/{n}")));
        } else if let Ok(bytes) = std::fs::read(&of) {
            self.add(path, &bytes);
        }
    }

    fn add(&mut self, path: &str, bytes: &[u8]) {
        // The sum, as which comes first is nothing of the JDK's.
        let one = path
            .bytes()
            .chain(bytes.iter().copied())
            .fold(path.len() as u64, |all, b| (all ^ b as u64).wrapping_mul(0x9e37_79b9_7f4a_7c15).rotate_left(23));
        self.name.check = self.name.check.wrapping_add(one);
        self.files.insert(path.into(), (self.bytes.len(), bytes.len()));
        self.bytes.extend(bytes);
    }

    /// With all of its files here.
    fn whole(mut self) -> Image {
        // The JDK looks whether the file itself is there, and may read it.
        self.files.insert("lib/modules".into(), (0, self.size));
        let mut i = Image(Arc::new(self));
        // Programs look for it, and start it. A JDK that was unpacked only in part has it too.
        let java = if i.file(WINDOWS).is_some() { "bin/java.exe" } else { "bin/java" };
        Arc::get_mut(&mut i.0).expect("nobody else has it yet").files.entry(java.into()).or_insert((0, 0));
        i
    }
}

fn of_android(path: &str, library: android::Library) -> Inner {
    let mut i = Inner {
        name: Name { path: path.into(), check: 0 },
        bytes: vec![],
        size: 0,
        files: BTreeMap::new(),
        packed: BTreeMap::new(),
        modules: BTreeMap::new(),
        names: vec![],
        dexes: library.dexes,
    };
    library.files.iter().for_each(|(name, bytes)| i.add(name, bytes));
    library.jars.iter().for_each(|(name, bytes)| i.add(name, bytes));
    for d in &i.dexes {
        // The file's own checksum, which covers all of it.
        i.name.check = (i.name.check ^ d.checksum() as u64).wrapping_mul(0x9e37_79b9_7f4a_7c15).rotate_left(23);
    }
    i
}

fn read(path: &str, bytes: Vec<u8>) -> Result<Inner, String> {
    let mut packed = BTreeMap::new();
    let inner = laid_out(path, bytes, &mut packed).ok_or(format!("{path} isn't written as a JDK's modules are"))?;
    match packed.values().find_map(|p| p.as_ref().err()) {
        Some(way) => Err(format!("{path} is compressed with {way}; determino reads jlink's --compress=zip-0 to zip-9")),
        None => Ok(Inner {
            packed: packed.into_iter().filter_map(|(at, n)| Some((at, (n.ok()?, OnceLock::new())))).collect(),
            ..inner
        }),
    }
}

/// What a compressed file begins with: a mark, its size there and later in 8 bytes each, where the names of the way and of its
/// settings are, and in one byte whether no other way was used before this one.
const MARK: u32 = 0xCAFE_FAFA;
const HEADER: usize = 29;

/// `packed` gets how long each compressed file is, by where it begins behind its header, or the way if it isn't zlib's.
fn laid_out(path: &str, bytes: Vec<u8>, packed: &mut BTreeMap<usize, Result<usize, String>>) -> Option<Inner> {
    // In the byte order of the processor that it is for.
    let is_big = bytes.starts_with(&0xCAFE_DADA_u32.to_be_bytes());
    let number = |i: usize| {
        let four = bytes.get(4 * i..4 * i + 4)?.try_into().ok()?;
        Some(if is_big { u32::from_be_bytes(four) } else { u32::from_le_bytes(four) })
    };
    if number(0)? != 0xCAFE_DADA {
        return None;
    }
    let (table, locations, texts) = (number(4)? as usize, number(5)? as usize, number(6)? as usize);
    // The header, the redirects, then for each resource where its attributes are.
    let offsets = 7 + table;
    let attributes = 4 * (offsets + table);
    let strings = attributes + locations;
    let resources = strings + texts;
    let text = |at: u64| {
        let s = bytes.get(strings + at as usize..)?;
        std::str::from_utf8(&s[..s.iter().position(|b| *b == 0)?]).ok()
    };
    let mut files = BTreeMap::new();
    let mut check = bytes.len() as u64;
    let mut modules = BTreeMap::new();
    let mut names: Vec<String> = vec![];
    for i in 0..table {
        let mut at = attributes + number(offsets + i)? as usize;
        // Module, parent, base, extension, offset, compressed size, size, and from version 1.1 on, what previews change.
        let mut a = [0u64; 9];
        loop {
            let head = *bytes.get(at)?;
            let (kind, n) = ((head >> 3) as usize, (head & 7) as usize + 1);
            if kind == 0 {
                break;
            }
            *a.get_mut(kind)? = bytes.get(at + 1..at + 1 + n)?.iter().fold(0, |v, b| v << 8 | *b as u64);
            at += 1 + n;
        }
        let module = text(a[1])?;
        if !module.is_empty() {
            check = (check ^ a[5] ^ (a[7] << 32)).wrapping_mul(0x9e37_79b9_7f4a_7c15).rotate_left(23);
            let (above, dot) = (text(a[2])?, if a[4] == 0 { "" } else { "." });
            let slash = if above.is_empty() { "" } else { "/" };
            let name = format!("{above}{slash}{}{dot}{}", text(a[3])?, text(a[4])?);
            let mut place = (resources + a[5] as usize, a[7] as usize);
            if a[6] != 0 {
                let header = bytes.get(place.0..place.0 + HEADER)?;
                let four = |i: usize| {
                    let four = header[i..i + 4].try_into().expect("four bytes");
                    if is_big {
                        u32::from_be_bytes(four)
                    } else {
                        u32::from_le_bytes(four)
                    }
                };
                if four(0) != MARK {
                    return None;
                }
                let way = text(four(20) as u64)?;
                let is_known = way == "zip" && header[28] != 0;
                place.0 += HEADER;
                bytes.get(place.0..place.0 + (a[6] as usize).checked_sub(HEADER)?)?;
                packed
                    .insert(place.0, if is_known { Ok((a[6] as usize).checked_sub(HEADER)?) } else { Err(way.into()) });
            }
            // Each module has one of these. Of other files two can have one name, or none any bytes.
            if name == "module-info.class" || files.contains_key(&name) || modules.contains_key(&place.0) {
                files.insert(format!("modules/{module}/{name}"), place);
            } else {
                let number = names.iter().position(|n| n == module).unwrap_or_else(|| {
                    names.push(module.into());
                    names.len() - 1
                });
                files.insert(name, place);
                modules.insert(place.0, number as u16);
            }
        }
    }
    bytes.get(resources..)?;
    let name = Name { path: path.into(), check };
    Some(Inner { name, files, packed: BTreeMap::new(), modules, names, dexes: vec![], size: bytes.len(), bytes })
}
