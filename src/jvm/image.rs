//! The JDK's class files, read where they are: `lib/modules` of a JDK on this computer; and with them the few files
//! outside it that its classes read, `conf` and the time zones. A class is there under its own name, and any file of a
//! module also as `modules/MODULE/NAME`. They are input, like a disk that never changes, so all copies of a world share
//! them; a written world has the file's name and a check on it, not its contents, and reads back only where the same JDK
//! is.
//!
//! The format is worked out from what the JDK's own reader does (libjimage): a header of seven numbers, two tables,
//! the attributes of each resource, texts, then the resources.

use crate::jvm::classfile::{ClassFile, Const, Member};
use crate::jvm::layout::Width;
use crate::jvm::version::Version;
use crate::os::system::System;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};

#[derive(Clone, Serialize, Deserialize)]
#[serde(try_from = "Name", into = "Name")]
pub struct Image(Arc<Inner>);

struct Inner {
    name: Name,
    bytes: Vec<u8>,
    /// Where each is in the bytes, and its size.
    files: BTreeMap<String, (usize, usize)>,
    /// By where it begins in the bytes: the module of each file that no other module has under the same name.
    modules: BTreeMap<usize, u16>,
    names: Vec<String>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Name {
    path: String,
    check: u64,
}

impl PartialEq for Image {
    fn eq(&self, o: &Self) -> bool {
        Arc::ptr_eq(&self.0, &o.0) || self.0.name == o.0.name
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
        let i = Image::open(&n.path)?;
        if i.0.name == n {
            Ok(i)
        } else {
            Err(format!("{} isn't the file it was", n.path))
        }
    }
}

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
        Image::open(&home.join("lib/modules").to_string_lossy())
    }

    pub fn open(path: &str) -> Result<Image, String> {
        // Read once by this program, however many worlds are made or read back.
        static OPEN: Mutex<Vec<Image>> = Mutex::new(Vec::new());
        let mut open = OPEN.lock().map_err(|e| e.to_string())?;
        if let Some(i) = open.iter().find(|i| i.0.name.path == path) {
            return Ok(i.clone());
        }
        let bytes = std::fs::read(path).map_err(|e| format!("{path}: {e}"))?;
        let size = bytes.len();
        let mut i = read(path, bytes).ok_or(format!("{path} isn't written as a JDK's modules are"))?;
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
            of_lib.iter().filter(|n| !left_out(n)).for_each(|n| i.outside(home, n));
            i.outside(home, "release");
            i.outside(home, "conf");
            ["bin/java", "bin/java.exe"].iter().for_each(|java| i.outside(home, java));
        }
        // The JDK looks whether the file itself is there, and may read it.
        i.files.insert("lib/modules".into(), (0, size));
        let mut i = Image(Arc::new(i));
        // Programs look for it, and start it. A JDK that was unpacked only in part has it too.
        let java = if i.system().is_windows() { "bin/java.exe" } else { "bin/java" };
        Arc::get_mut(&mut i.0).expect("nobody else has it yet").files.entry(java.into()).or_insert((0, 0));
        open.push(i.clone());
        Ok(i)
    }

    /// The directory of its JDK.
    pub fn home(&self) -> &std::path::Path {
        std::path::Path::new(&self.0.name.path).ancestors().nth(2).expect("lib/modules is under it")
    }

    /// Which JDK's it is, by the version of its class files.
    pub fn version(&self) -> Option<Version> {
        let major = self.file("java/lang/Object.class")?.get(6..8)?;
        Some(Version(u16::from_be_bytes([major[0], major[1]]).checked_sub(44)?))
    }

    /// Its whole version, as [25, 0, 5, 1]; empty if it doesn't say.
    pub fn release(&self) -> Vec<u16> {
        self.says("VERSION_NUMBER").iter().flat_map(|t| t.split('.')).map_while(|n| n.parse().ok()).collect()
    }

    /// One of the texts that the build wrote into a class, by the name that it has there.
    pub(crate) fn says(&self, name: &str) -> Option<String> {
        let class = ClassFile::read(self.file("java/lang/VersionProps.class")?).ok()?;
        let constant = class.fields.iter().find(|f| f.name == name)?.constant?;
        class.text(constant).ok().map(String::from)
    }

    /// How long the addresses of its processors are, which the build wrote into a class.
    pub fn width(&self) -> Width {
        let bits = || {
            let class = ClassFile::read(self.file("jdk/internal/util/PlatformProps.class")?).ok()?;
            let is = |f: &&Member| f.name == "TARGET_ARCH_BITS";
            class.get(class.fields.iter().find(is)?.constant?).ok().cloned()
        };
        if matches!(bits(), Some(Const::Int(32))) {
            Width::Bits32
        } else {
            Width::Bits64
        }
    }

    /// Which system's it is, by a class that only that one has.
    pub fn system(&self) -> System {
        if self.file("sun/nio/ch/KQueue.class").is_some() {
            System::Mac
        } else if self.file("java/io/WinNTFileSystem.class").is_some() {
            System::Windows
        } else {
            System::Linux
        }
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
    #[cfg(test)]
    pub(crate) fn below<'a>(&'a self, begins: &'a str) -> impl Iterator<Item = &'a str> {
        self.0.files.keys().map(|k| &**k).filter(move |k| k.starts_with(begins))
    }

    /// A file of the JDK's modules, or one of those outside, by its path.
    pub fn file(&self, path: &str) -> Option<&[u8]> {
        let mut found = self.0.files.get(path);
        if let Some((module, name)) = path.strip_prefix("modules/").and_then(|p| p.split_once('/')) {
            let is = |at: &usize| self.0.modules.get(at).is_some_and(|m| self.0.names[*m as usize] == module);
            found = found.or_else(|| self.0.files.get(name).filter(|(at, _)| is(at)));
        }
        found.map(|(at, n)| &self.0.bytes[*at..at + n])
    }
}

impl Inner {
    /// A file of the JDK's directory, or all in one of its directories. One that isn't there isn't here either.
    fn outside(&mut self, home: &std::path::Path, path: &str) {
        let of = home.join(path);
        if let Ok(all) = std::fs::read_dir(&of) {
            let mut names: Vec<_> = all.flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect();
            names.sort();
            names.iter().for_each(|n| self.outside(home, &format!("{path}/{n}")));
        } else if let Ok(bytes) = std::fs::read(&of) {
            for b in path.bytes().chain(bytes.iter().copied()) {
                self.name.check = (self.name.check ^ b as u64).wrapping_mul(0x9e37_79b9_7f4a_7c15).rotate_left(23);
            }
            self.files.insert(path.into(), (self.bytes.len(), bytes.len()));
            self.bytes.extend(bytes);
        }
    }
}

fn read(path: &str, bytes: Vec<u8>) -> Option<Inner> {
    let number = |i: usize| Some(u32::from_le_bytes(bytes.get(4 * i..4 * i + 4)?.try_into().ok()?));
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
        // Module, parent, base, extension, offset, compressed size, size.
        let mut a = [0u64; 8];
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
        if a[6] == 0 && !module.is_empty() {
            check = (check ^ a[5] ^ (a[7] << 32)).wrapping_mul(0x9e37_79b9_7f4a_7c15).rotate_left(23);
            let (above, dot) = (text(a[2])?, if a[4] == 0 { "" } else { "." });
            let slash = if above.is_empty() { "" } else { "/" };
            let name = format!("{above}{slash}{}{dot}{}", text(a[3])?, text(a[4])?);
            let place = (resources + a[5] as usize, a[7] as usize);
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
    Some(Inner { name: Name { path: path.into(), check }, files, modules, names, bytes })
}
