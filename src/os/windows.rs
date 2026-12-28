//! What Windows has beside what its kernel does as others do: paths with a drive, and how an open file is shared.
//!
//! The disk here has paths as Linux's: `C:\tmp\a` is its `/tmp/a`. Java's native methods give paths in Windows's way and
//! are given such; they are translated where they come to the kernel (`inside`) and where they leave (`outside`).
//!
//! Who opens a file says what others may do with it meanwhile: read it, write to it, or take its name away. `java.io`
//! never allows the last. So deletes and renames fail there that go well elsewhere, and only while the file is open.
//!
//! Known from the JDK's sources, read for facts, from Microsoft's pages, and from what a Windows 11 did with NTFS.

use crate::disk::{Error, Node, Place};
use crate::guest::Request;
use crate::os::clock::Deadline;
use crate::os::{flags, Machine};

/// The path as the disk has it. Simple: one drive, C, and its root is where every process is.
pub(crate) fn inside(path: &str) -> Result<String, Error> {
    let plain = path.strip_prefix(r"\\?\").or(path.strip_prefix(r"\\.\"));
    let as_it_is = plain.is_some();
    let path = plain.unwrap_or(path);
    if plain.is_none() && path.starts_with(r"\\") {
        return Err("ENOSHARE");
    }
    let below = match path.as_bytes() {
        [b'c' | b'C', b':', ..] => &path[2..],
        [d, b':', ..] if d.is_ascii_alphabetic() && path.len() == 2 => return Err("ENOTDIR"),
        [d, b':', b'\\' | b'/', ..] if d.is_ascii_alphabetic() => return Err("ENOTDIR"),
        _ => path,
    };
    let is_end = |c: char| c == '\\' || (c == '/' && !as_it_is);
    let mut out = String::new();
    let mut names = below.split(is_end).peekable();
    while let Some(name) = names.next() {
        // Only the last can have a second part.
        let (file, more) = match crate::disk::streams::split(name).filter(|_| names.peek().is_none()) {
            Some((file, stream)) => (file, stream),
            None => (name, ""),
        };
        let is_wrong = |c: char| c < ' ' || "<>\"|?*:/".contains(c);
        if file.chars().chain(more.chars()).any(is_wrong) || name.ends_with(':') {
            return Err("ENONAME");
        }
        let name = if more.is_empty() { file.to_string() } else { format!("{file}:{more}") };
        let name = &name[..];
        // Its last points and blanks aren't part of a name, but for these two.
        let name = if as_it_is || name == "." || name == ".." { name } else { name.trim_end_matches(['.', ' ']) };
        if !name.is_empty() {
            out += "/";
            out += name;
        }
    }
    if out.is_empty() || (below.ends_with(is_end) && !out.ends_with('/')) {
        out += "/";
    }
    Ok(out)
}

/// A path that doesn't say from where is meant from this directory.
pub(crate) fn from(directory: &str, path: &str) -> String {
    let (drive, rest) = path.split_at(if path.as_bytes().get(1) == Some(&b':') { 2 } else { 0 });
    let is_whole = rest.starts_with(['\\', '/']) || !(drive.is_empty() || drive.eq_ignore_ascii_case("c:"));
    if is_whole || path.is_empty() {
        path.into()
    } else {
        format!("{directory}\\{rest}")
    }
}

/// The parts of a command line as C's library takes it apart, and so `java.exe` too. The first is the program: a
/// backslash is nothing special there. With each, whether it has a `*` or `?` that isn't in quotes.
pub(crate) fn parts(line: &str) -> Vec<(String, bool)> {
    let mut all = Vec::new();
    let mut left = line.trim_start_matches([' ', '\t']).chars().peekable();
    while left.peek().is_some() {
        let (mut part, mut quoted, mut is_wild) = (String::new(), false, false);
        loop {
            let slashes = if all.is_empty() { 0 } else { std::iter::from_fn(|| left.next_if_eq(&'\\')).count() };
            let quote = left.next_if_eq(&'"').is_some();
            // Before a quote each two are one, and one left over takes the quote's meaning away.
            part.extend(std::iter::repeat_n('\\', if quote { slashes / 2 } else { slashes }));
            // One that is meant, by a backslash or by a second one within quotes.
            let is_meant = |left: &mut std::iter::Peekable<_>| {
                slashes % 2 == 1 || quoted && !all.is_empty() && left.next_if_eq(&'"').is_some()
            };
            if quote && is_meant(&mut left) {
                part.push('"');
            } else if quote {
                quoted = !quoted;
            } else {
                match left.next() {
                    Some(' ' | '\t') if !quoted => break,
                    Some(c) => {
                        is_wild |= !quoted && matches!(c, '*' | '?');
                        part.push(c);
                    }
                    None => break,
                }
            }
        }
        all.push((part, is_wild));
        while left.next_if(|c| matches!(c, ' ' | '\t')).is_some() {}
    }
    all
}

/// The disk's path as Windows has it.
pub(crate) fn outside(path: &str) -> String {
    format!("C:{}", if path == "/" { "\\".into() } else { path.replace('/', "\\") })
}

/// What `CreateFile` is told, as flags for the kernel here: what for, what others may, what if it is there or isn't, and
/// the rest.
pub(crate) fn flags_of(access: u32, shares: u32, what: u32, more: u32) -> u32 {
    let (read, write) = (access & 0x8000_0001 != 0, access & 0x4000_0002 != 0);
    let append = access & 4 != 0 && !write;
    let mut out = match (read, write || append) {
        (true, true) => flags::READ_AND_WRITE,
        (false, true) => flags::WRITE,
        (true, false) => 0,
        // Only to ask about it, or to give it another time.
        (false, false) => flags::ASKS,
    };
    out |= if append { flags::APPEND } else { 0 };
    for (bit, flag) in [(1, flags::NO_READING), (2, flags::NO_WRITING), (4, flags::NO_DELETING)] {
        out |= if shares & bit == 0 && out & flags::ASKS == 0 { flag } else { 0 };
    }
    out |= match what {
        1 => flags::MAKE | flags::NEW,
        2 => flags::MAKE | flags::CUT,
        4 => flags::MAKE,
        5 => flags::CUT,
        _ => 0,
    };
    // Directories open only if one says so.
    out |= if more & 0x0200_0000 == 0 { flags::NO_DIRECTORY } else { 0 };
    out |= if more & 0x0400_0000 != 0 { flags::GOES } else { 0 };
    out |= if more & 0x0020_0000 != 0 { flags::LINK_ITSELF } else { 0 };
    out | if more & 0x8000_0000 != 0 { flags::ALL_SAFE } else { 0 }
}

/// A time in nanoseconds since 1970 as Windows keeps it: in tenths of a millionth of a second, since 1601.
pub(crate) fn file_time(nanos: i64) -> i64 {
    nanos.div_euclid(100) + 116_444_736_000_000_000
}

const ONLY_READ: u32 = 1;
const HIDDEN: u32 = 2;
const SYSTEM: u32 = 4;
pub(crate) const DIRECTORY: u32 = 0x10;
const TO_ARCHIVE: u32 = 0x20;
/// It is a link, or something else that leads elsewhere.
const LEADS: u32 = 0x400;
/// Which kind of such: a symbolic link.
const LINK: u32 = 0xA000_000C;
/// Where in a mode the rest of what Windows keeps of a file stands: whether it is hidden or the system's; whether it is a
/// directory's, only to be read, which hinders nothing; and whether it isn't as when it was made, to be archived or not.
const KEPT: u32 = 16;

fn is_link(mode: i64) -> bool {
    mode & 0o170000 == 0o120000
}

/// The mode of a new link. It says itself whether it leads to a directory.
pub(crate) fn mode_of_link(to_directory: bool) -> u32 {
    0o777 | if to_directory { DIRECTORY << KEPT } else { 0 }
}

/// Where a link leads, as it is kept here: `C:\tmp\a` as `/tmp/a`.
pub(crate) fn link_inside(to: &str) -> Result<String, Error> {
    let is_whole = to.starts_with(['\\', '/']) || to.as_bytes().get(1) == Some(&b':');
    if is_whole {
        inside(to)
    } else {
        Ok(to.replace('\\', "/"))
    }
}

/// The same as Windows has it.
pub(crate) fn link_outside(to: &str) -> String {
    if to.starts_with('/') {
        outside(to)
    } else {
        to.replace('/', "\\")
    }
}

/// What `FSCTL_GET_REPARSE_POINT` says of a link: its kind, and the path in letters of two bytes, once to be followed and
/// once to be shown.
pub(crate) fn link_data(to: &str) -> Vec<u8> {
    let path: Vec<u8> = to.encode_utf16().flat_map(u16::to_le_bytes).collect();
    let count = path.len() as u16;
    let mut out = LINK.to_le_bytes().to_vec();
    // The length of what comes, nothing, where each path begins and how long it is, and whether it is from here.
    for n in [12 + 2 * count, 0, 0, count, count, count, !to.contains(':') as u16, 0] {
        out.extend(n.to_le_bytes());
    }
    out.extend([&path[..], &path[..]].concat());
    out
}

/// A file's attributes, by its mode here.
pub(crate) fn attributes(mode: i64) -> u32 {
    if is_link(mode) {
        return LEADS | if (mode >> KEPT) as u32 & DIRECTORY != 0 { DIRECTORY } else { TO_ARCHIVE };
    }
    let kept = (mode >> KEPT) as u32 & 0x27;
    if mode & 0o170000 == 0o040000 {
        return 0x10 | kept;
    }
    match kept ^ TO_ARCHIVE | if mode & 0o200 == 0 { ONLY_READ } else { 0 } {
        // There is one that says that there are none.
        0 => 0x80,
        a => a,
    }
}

/// The mode of a file with this one, once it is given these.
pub(crate) fn with_attributes(mode: u32, is_directory: bool, a: u32) -> u32 {
    let (rights, all) = (mode & 0o777, a & (HIDDEN | SYSTEM | TO_ARCHIVE));
    if is_directory {
        return rights | (all | a & ONLY_READ) << KEPT;
    }
    let rights = if a & ONLY_READ == 0 { rights | 0o222 } else { rights & !0o222 };
    rights | (all ^ TO_ARCHIVE) << KEPT
}

/// Hidden, or the system's.
pub(crate) fn is_hidden(mode: u32) -> bool {
    mode >> KEPT & (HIDDEN | SYSTEM) != 0
}

/// How `GetFileInformationByHandle` and its like lay out what `Stat` says of a file: mode, number, names, size, time.
pub(crate) enum Layout {
    /// WIN32_FILE_ATTRIBUTE_DATA.
    ByPath,
    /// The beginning of WIN32_FIND_DATA.
    Found,
    ByHandle,
}

pub(crate) fn laid_out(stat: &[i64], layout: Layout) -> Vec<u8> {
    let time = file_time(stat[4]).to_le_bytes();
    let is_directory = stat[0] & 0o170000 == 0o040000;
    let size = if is_directory || is_link(stat[0]) { 0 } else { stat[3] };
    let mut out = attributes(stat[0]).to_le_bytes().to_vec();
    (0..3).for_each(|_| out.extend(time));
    if let Layout::ByHandle = layout {
        out.extend(VOLUME.to_le_bytes());
    }
    out.extend(((size >> 32) as u32).to_le_bytes());
    out.extend((size as u32).to_le_bytes());
    if let Layout::ByHandle = layout {
        out.extend((stat[2] as u32).to_le_bytes());
        out.extend(0u32.to_le_bytes());
        out.extend((stat[1] as u32).to_le_bytes());
    }
    if let Layout::Found = layout {
        out.extend(if is_link(stat[0]) { LINK } else { 0 }.to_le_bytes());
    }
    out
}

/// Each user has a folder of their own for that.
pub(crate) const TEMPORARY: &str = "/Users/user/AppData/Local/Temp";

/// The disk's number.
pub(crate) const VOLUME: u32 = 0x0C0C_0C0C;

/// How long one step of the clock is by which the kernel ends waits, in nanoseconds: 64 in a second.
const TICK: i64 = 15_625_000;

impl Machine {
    /// Before when a timed park or wait can't be over: Windows counts its time from the last step of the coarse clock,
    /// which was up to one step ago. `Thread.sleep` waits on when that happens.
    fn at_the_earliest(&self, r: &Request) -> Option<Deadline> {
        let (Request::Park(until) | Request::Woken { until, .. }) = r else { return None };
        let until = until.filter(|_| self.disk.system.is_windows())?;
        Some(Deadline { at: until.at.saturating_sub(TICK), ..until })
    }

    /// How many cycles until a wait can be over early.
    pub(crate) fn nearly(&self, r: &Request) -> Option<u64> {
        self.clocks.left(&self.counter, self.at_the_earliest(r)?).filter(|n| *n > 0)
    }

    /// Could it be over now, though its time by the finer clock hasn't come?
    pub(crate) fn is_nearly_over(&self, p: u32, t: u32, r: &Request) -> bool {
        self.at_the_earliest(r).is_some_and(|nearly| self.clocks.reached(&self.counter, nearly))
            && self.timer(r).is_some()
            && !self.processes[p as usize].monitors.roused.contains(&t)
    }

    /// May it be opened like that, beside those who have it open?
    pub(crate) fn shares(&self, place: &Place, wants: u32) -> Result<(), Error> {
        let (reads, writes) = (wants & 3 != flags::WRITE, wants & 3 != 0);
        if wants & flags::ASKS != 0 {
            return Ok(());
        }
        for o in self.open.values().filter(|o| o.place() == Some(place) && o.flags & flags::ASKS == 0) {
            let (read, written) = (o.flags & 3 != flags::WRITE, o.flags & 3 != 0);
            let no = |flags: u32, reads: bool, writes: bool| {
                (flags & flags::NO_READING != 0 && reads) || (flags & flags::NO_WRITING != 0 && writes)
            };
            if no(o.flags, reads, writes) || no(wants, read, written) {
                return Err("ESHARED");
            }
        }
        self.may_cut(place, wants & flags::CUT != 0)
    }

    /// Nobody makes a file shorter that is mapped.
    pub(crate) fn may_cut(&self, place: &Place, cuts: bool) -> Result<(), Error> {
        let Place::Node(n) = place else { return Ok(()) };
        if cuts && self.processes.iter().any(|p| p.memory.space.file(*n).is_some()) {
            return Err("EMAPPED");
        }
        Ok(())
    }

    /// May the file's name go, or become another?
    pub(crate) fn may_go(&self, n: Node) -> Result<(), Error> {
        for n in self.disk.streams(n).chain([n]) {
            let mut has = self.open.values().filter(|o| o.place() == Some(&Place::Node(n)));
            if has.any(|o| o.flags & flags::NO_DELETING != 0) {
                return Err("ESHARED");
            }
        }
        Ok(())
    }

    /// Something else is to have this one's name: not while it is in use, however it was opened.
    pub(crate) fn may_be_replaced(&self, n: Node) -> Result<(), Error> {
        let is_open = self.open.values().any(|o| o.place() == Some(&Place::Node(n)));
        let is_mapped = self.processes.iter().any(|p| p.memory.space.file(n).is_some());
        if is_open || is_mapped || self.disk.directory(n).is_some() || self.disk.nodes[&n].mode & 0o200 == 0 {
            return Err("EACCES");
        }
        Ok(())
    }

    /// A directory keeps its name while anything below it is open.
    pub(crate) fn holds_nothing_open(&self, n: Node) -> Result<(), Error> {
        let mut below: Vec<Node> = self.disk.directory(n).into_iter().flat_map(|d| d.values().copied()).collect();
        while let Some(n) = below.pop() {
            if self.open.values().any(|o| o.place() == Some(&Place::Node(n))) {
                return Err("EACCES");
            }
            below.extend(self.disk.directory(n).into_iter().flat_map(|d| d.values()));
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_command_line_is_taken_apart_as_cs_library_does_it() {
        for (line, all) in [
            (r#""C:\a b\x.exe" one "two words" """#, &[r"C:\a b\x.exe", "one", "two words", ""][..]),
            (r#"x a\\b "a\\" a\"b "a\\\"b" c\"#, &["x", r"a\\b", r"a\", r#"a"b"#, r#"a\"b"#, r"c\"]),
            (r#"x "a""b" p"q r"s"#, &["x", r#"a"b"#, "pq rs"]),
            ("  x  y ", &["x", "y"]),
        ] {
            assert_eq!(super::parts(line), all.iter().map(|p| (p.to_string(), false)).collect::<Vec<_>>(), "{line}");
        }
        let are_wild: Vec<_> = super::parts(r#"x * "*" a"b"? "a b*""#).into_iter().map(|p| p.1).collect();
        assert_eq!(are_wild, [false, true, false, true, false]);
    }

    #[test]
    fn a_path_is_meant_from_a_directory() {
        for (path, whole) in [("a", r"C:\d\a"), ("c:a", r"C:\d\a"), (r"\a", r"\a"), (r"C:\a", r"C:\a"), ("d:a", "d:a")]
        {
            assert_eq!(super::from(r"C:\d", path), whole);
        }
    }

    #[test]
    fn a_path_goes_in_and_out() {
        for (path, there) in [
            (r"C:\tmp\a", Ok("/tmp/a")),
            (r"c:/tmp/a.", Ok("/tmp/a")),
            (r"\\?\C:\tmp\a.", Ok("/tmp/a.")),
            (r"C:\", Ok("/")),
            ("a", Ok("/a")),
            (r"C:\tmp\", Ok("/tmp/")),
            (r"\tmp\..\a", Ok("/tmp/../a")),
            (r"D:\a", Err("ENOTDIR")),
            (r"C:\a*b", Err("ENONAME")),
            (r"\\server\share", Err("ENOSHARE")),
        ] {
            assert_eq!(inside(path), there.map(String::from), "{path}");
        }
        assert_eq!((outside("/tmp/a"), outside("/")), (r"C:\tmp\a".into(), r"C:\".into()));
    }

    #[test]
    fn a_time_is_kept_in_tenths_of_a_millionth_of_a_second() {
        assert_eq!(file_time(1_234_567_899), 116_444_736_000_000_000 + 12_345_678);
        assert_eq!(file_time(0), 116_444_736_000_000_000);
    }
}
