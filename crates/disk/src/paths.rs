//! From a path to a file: names, links, and the letters that a system takes for the same.

use super::*;
use crate::system::System;
use crate::windows;
use determino_base::random::mixed;
use std::borrow::Cow;
use std::collections::BTreeMap;

impl Disk {
    /// What a program's path is on the disk.
    pub fn here(&self, path: &str) -> Result<String, Error> {
        if self.system == System::Linux && path.len() >= self.system.longest_path() {
            return Err("ENAMETOOLONG");
        }
        if self.system.is_windows() {
            windows::to_disk_path(path)
        } else {
            Ok(path.into())
        }
    }

    /// What a path is for a program.
    pub fn absolute(&self, path: &str) -> String {
        if self.system.is_windows() {
            windows::to_windows_path(path)
        } else {
            path.into()
        }
    }

    /// As Windows gives it: what is there with the names that it has, and what isn't as it was said. Links stay.
    pub(super) fn real_or_not(&self, path: &str) -> String {
        let (mut there, mut rest) = (plain(path), String::new());
        loop {
            if let Ok(real) = self.stored_path(&there) {
                return format!("{}{rest}", if real == "/" { "" } else { &real });
            }
            let Some((above, name)) = there.rsplit_once('/') else { return rest };
            rest = format!("/{name}{rest}");
            there = if above.is_empty() { "/".into() } else { above.into() };
        }
    }

    /// What `File.getCanonicalPath` gives on Windows.
    fn canonical(&self, path: &str) -> Result<String, Error> {
        let (path, ends) = match windows::canonical(path)? {
            windows::Canonical::Nul(name) => return Ok(name),
            windows::Canonical::Path(path, ends) => (path, ends),
        };
        // It asks for each name in its directory, where some letters stand for others.
        let mut there = String::new();
        for name in path.split('/').filter(|n| !n.is_empty()) {
            let folder = if there.is_empty() { "/" } else { &there };
            let found = name.contains(['<', '>', '"']).then(|| self.listed(&self.find(folder).ok()?)).flatten();
            // There, the last name is the only one, and loses its blanks.
            let less = name.trim_end_matches(['.', ' ']);
            let is_there = |name: &str| self.find_nofollow(&format!("{there}/{name}")).is_ok();
            let name = if less != name && !less.is_empty() && is_there(less) { less } else { name };
            let asked = letters::large(name);
            let found = found.and_then(|all| all.into_iter().find(|n| windows::fits(&letters::large(n), &asked)));
            there = format!("{there}/{}", found.as_deref().unwrap_or(name));
        }
        let real = self.real_or_not(if there.is_empty() { "/" } else { &there });
        Ok(self.absolute(if real.is_empty() { "/" } else { &real }) + if ends { "\\" } else { "" })
    }

    /// The same for POSIX, without links. One that leads nowhere stays.
    pub(super) fn without_links_or_not(&self, path: &str) -> String {
        if self.next_link(path, true).is_none() {
            return plain(path);
        }
        let (mut there, mut rest) = (path.trim_end_matches('/'), String::new());
        while let Some((above, name)) = there.rsplit_once('/') {
            if let Ok(real) = self.canonicalize(there) {
                return plain(&format!("{real}{rest}"));
            }
            (there, rest) = (above, format!("/{name}{rest}"));
        }
        plain(path)
    }

    /// What the kernel answers of a path that is only asked about: what is there (stat), or its name without links, which
    /// has to be there or not.
    pub fn asked(&self, path: &str, real: Option<bool>) -> Result<Asked, Error> {
        if self.system.is_windows() && real == Some(false) {
            return Ok(Asked::Bytes(self.canonical(path)?.into_bytes()));
        }
        let path = &self.here(path)?;
        match real {
            Some(true) if self.system.is_windows() => {
                // A device has no final path.
                self.find(path).and_then(|place| if let Place::Device(_) = place { Err("EINVAL") } else { Ok(()) })?;
                Ok(Asked::Bytes(self.absolute(&self.canonicalize(path)?).into_bytes()))
            }
            None => self.asked_of(&self.find(path)?),
            // Its `realpath` goes name by name: `.` and `..` after a file's name don't go wrong.
            Some(true) if self.system.is_mac() => {
                let mut real = String::new();
                for name in path.split('/').filter(|n| !n.is_empty() && *n != ".") {
                    if name == ".." {
                        real.truncate(real.rfind('/').unwrap_or(0));
                    } else {
                        real = self.canonicalize(&format!("{real}/{name}"))?;
                    }
                }
                Ok(Asked::Bytes(if real.is_empty() { "/".into() } else { real }.into_bytes()))
            }
            Some(must) => match self.canonicalize(path) {
                Err(e) if must => Err(e),
                Err(_) => Ok(Asked::Bytes(self.without_links_or_not(path).into_bytes())),
                Ok(path) => Ok(Asked::Bytes(path.into_bytes())),
            },
        }
    }

    /// The same of what the path has led to. Windows says nothing of a device by its path.
    pub fn asked_of(&self, place: &Place) -> Result<Asked, Error> {
        match place {
            Place::Device(_) if self.system.is_windows() => Err("EINVAL"),
            place @ Place::Node(_) | place @ Place::Jdk(_) | place @ Place::Device(_) => {
                Ok(Asked::About(self.about(place)))
            }
        }
    }

    pub fn directory(&self, n: Node) -> Option<&BTreeMap<String, Node>> {
        match &self.nodes.get(&n)?.what {
            FileKind::Directory(d) => Some(d),
            FileKind::File(_) => None,
        }
    }

    /// What a directory has under a name: the name as it has it, and the file. On macOS another name can be the same one,
    /// in large letters or with its accents apart.
    pub(super) fn entry<'a>(&'a self, d: Node, name: &'a str) -> Option<(&'a str, Node)> {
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
            System::Windows => {
                exact.or_else(|| same(letters::large)).or_else(|| names.get_key_value(self.long_name(names, name)?))
            }
        };
        found.map(|(name, n)| (&name[..], *n))
    }

    /// Whose short name on Windows this is. Simple: they are given by the age of the files that are there, whatever went
    /// or was moved.
    fn long_name<'a>(&self, names: &'a BTreeMap<String, Node>, name: &str) -> Option<&'a str> {
        if !name.contains('~') || name.len() > 12 {
            return None;
        }
        let mut all: Vec<(Node, &str)> = names.iter().map(|(name, n)| (*n, &name[..])).collect();
        all.sort();
        let all: Vec<&str> = all.into_iter().map(|n| n.1).collect();
        windows::short_names(&all).into_iter().find(|n| n.0.eq_ignore_ascii_case(name)).map(|n| n.1)
    }

    pub fn has(&self, d: Node, name: &str) -> bool {
        self.entry(d, name).is_some()
    }

    /// Is that file there under this name still? Or that stream of it.
    pub fn points_to(&self, d: Node, name: &str, to: Node) -> bool {
        self.entry(d, name).is_some_and(|e| e.1 == to)
    }

    /// The name that the directory has for this one, or this one.
    pub fn stored_name(&self, d: Node, name: &str) -> String {
        self.entry(d, name).map_or(name, |e| e.0).into()
    }

    /// The path of a file of the JDK's.
    pub fn library_path(&self, name: &str) -> String {
        self.jdk.as_ref().map_or(name.into(), |j| j.path_of(name))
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
    pub(super) fn walk<'a>(&self, path: &'a str) -> Result<(Vec<Node>, Option<&'a str>), Error> {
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
    pub(super) fn is_way(&self, d: Node) -> bool {
        self.system.is_windows() || self.lets(d, 1)
    }

    pub fn is_link(&self, n: Node) -> bool {
        self.nodes.get(&n).is_some_and(File::is_link)
    }

    /// The path with what the first link in it leads to in that one's place; none if there is no link in it. `last`: also if
    /// it is the last name.
    pub(super) fn next_link(&self, path: &str, last: bool) -> Option<String> {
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
                        let FileKind::File(there) = &self.nodes[&n].what else { return None };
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
        if self.jdk.as_ref().is_some_and(|j| j.is_at(path)) {
            return Err("EROFS");
        }
        if let Some(Ok(d)) = self.device(path) {
            return Err(match d {
                _ if self.system.is_windows() => "EINVAL",
                Device::Folder => "EBUSY",
                Device::Null | Device::Zero | Device::Full | Device::Random | Device::Urandom => "EACCES",
            });
        }
        // That is a directory which is there, and never a name to give or to take away.
        if path.ends_with("/.") && !self.system.is_windows() {
            return self.walk(path).and(Err("EINVAL"));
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
    pub(super) fn device(&self, path: &str) -> Option<Result<Device, Error>> {
        if self.system.is_windows() {
            // It is in every directory, and none tells.
            let (above, name) = path.rsplit_once('/').unwrap_or(("", path));
            if !windows::is_nul(name) {
                return None;
            }
            let is_there = matches!(self.find(if above.is_empty() { "/" } else { above }), Ok(Place::Node(d)) if self.directory(d).is_some());
            return Some(if is_there { Ok(Device::Null) } else { Err("ENOTDIR") });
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
        let place = self.place(&self.without_links(path, true)?)?;
        self.leads_as_it_says(path, &place)?;
        Ok(place)
    }

    /// Windows's links say whether they lead to a directory. One that says it wrongly can't be opened.
    pub fn leads_as_it_says(&self, path: &str, place: &Place) -> Result<(), Error> {
        if !self.system.is_windows() {
            return Ok(());
        }
        let is_directory = matches!(place, Place::Node(n) if self.directory(*n).is_some());
        match self.find_nofollow(path) {
            Ok(Place::Node(n)) if self.is_link(n) && self.links_directory(n) != is_directory => {
                Err(if is_directory { "EACCES" } else { "ENODIRECTORY" })
            }
            _ => Ok(()),
        }
    }

    /// It is one of Windows's links that say that they lead to a directory.
    pub fn links_directory(&self, n: Node) -> bool {
        self.is_link(n) && windows::attributes(self.nodes[&n].mode as i64) & windows::DIRECTORY != 0
    }

    /// The same, but if the last name is a link's: the link.
    pub fn find_nofollow(&self, path: &str) -> Result<Place, Error> {
        self.place(&self.without_links(path, false)?)
    }

    /// There is no link in the path, but perhaps at its end.
    pub(super) fn place(&self, path: &str) -> Result<Place, Error> {
        if let Some(jdk) = self.jdk.as_ref().filter(|j| j.is_at(path)) {
            let path = plain(path);
            let Some(below) = jdk.name_at(&path) else { return self.place(&path) };
            return if jdk.file(below).is_some() || jdk.has_package(below) {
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
    pub fn canonicalize(&self, path: &str) -> Result<String, Error> {
        let place = self.find(path)?;
        let path = plain(&self.without_links(path, true)?);
        if self.system == System::Linux || !matches!(place, Place::Node(_)) {
            return Ok(path);
        }
        self.stored_path(&path)
    }

    /// The path with each name as the disk has it, if all of it is there. Its links stay as they are.
    fn stored_path(&self, path: &str) -> Result<String, Error> {
        if !matches!(self.find_nofollow(path)?, Place::Node(_)) {
            return Ok(plain(path));
        }
        let path = plain(path);
        let (mut d, mut out) = (ROOT, String::new());
        for name in path.split('/').filter(|n| !n.is_empty()) {
            let (kept, n) = self.entry(d, name).ok_or("ENOENT")?;
            out += "/";
            out += kept;
            d = match self.find(&out) {
                Ok(Place::Node(to)) if self.is_link(n) => to,
                _ => n,
            };
        }
        Ok(if out.is_empty() { "/".into() } else { out })
    }
}
