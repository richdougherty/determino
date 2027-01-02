//! What Windows has of files that others don't: paths with a drive, attributes, and how its calls lay them out.
//!
//! The disk here has paths as Linux's: `C:\tmp\a` is its `/tmp/a`. Java's native methods give paths in Windows's way and
//! are given such; they are translated where they come to the kernel (`to_disk_path`) and where they leave (`to_windows_path`).

use crate::Error;

/// A path that Windows has tidied: the names in it, and whether it says that it is a directory's.
struct Tidy<'a> {
    names: Vec<&'a str>,
    is_directory: bool,
}

/// What `GetFullPathName` makes of a path, before any file is looked at: `.` goes, and `..` with the name before it, whether
/// or not that is there. A name in the middle loses one point at its end, the last loses all points and blanks. After
/// `\\?\` everything is meant as it is. Simple: one drive, C, which this computer also shares as `C$`.
fn tidy(path: &str) -> Result<Tidy<'_>, Error> {
    let exact = path.strip_prefix(r"\\?\");
    let below = match exact.or(path.strip_prefix(r"\\.\")) {
        Some(path) => path,
        None if path.starts_with(r"\\") || path.starts_with("//") => {
            let mut parts = path[2..].splitn(3, ['\\', '/']);
            let (host, share) = (parts.next().unwrap_or(""), parts.next().unwrap_or(""));
            if !(host.eq_ignore_ascii_case("localhost") || host == "127.0.0.1") || !share.eq_ignore_ascii_case("c$") {
                return Err("ENOSHARE");
            }
            parts.next().unwrap_or("")
        }
        None => path,
    };
    let below = match below.as_bytes() {
        [b'c' | b'C', b':', ..] => &below[2..],
        [d, b':', ..] if d.is_ascii_alphabetic() && below.len() == 2 => return Err("ENOTDIR"),
        [d, b':', b'\\' | b'/', ..] if d.is_ascii_alphabetic() => return Err("ENOTDIR"),
        _ => below,
    };
    if exact.is_some() {
        let names = below.split('\\').filter(|n| !n.is_empty()).collect();
        return Ok(Tidy { names, is_directory: below.ends_with('\\') });
    }
    let is_end = |c: char| c == '\\' || c == '/';
    let all: Vec<&str> = below.split(is_end).filter(|n| !n.is_empty()).collect();
    let (mut names, mut is_directory) = (Vec::new(), below.ends_with(is_end));
    for (i, name) in all.iter().enumerate() {
        let one_less = name.strip_suffix('.').filter(|n| !n.ends_with('.'));
        let name = match *name {
            "." => continue,
            ".." => {
                names.pop();
                continue;
            }
            name if i + 1 == all.len() && !is_directory => name.trim_end_matches(['.', ' ']),
            name => one_less.unwrap_or(name),
        };
        if name.is_empty() {
            is_directory = true;
        } else {
            names.push(name);
        }
    }
    Ok(Tidy { names, is_directory })
}

/// Is that a name for the device that forgets everything? It has it in every directory.
pub fn is_nul(name: &str) -> bool {
    name.strip_suffix(':').unwrap_or(name).eq_ignore_ascii_case("nul")
}

/// The path as the disk has it.
pub fn to_disk_path(path: &str) -> Result<String, Error> {
    let Tidy { names, mut is_directory } = tidy(path)?;
    let mut out = String::new();
    for (i, name) in names.iter().enumerate() {
        let is_last = i + 1 == names.len();
        if is_last && is_nul(name) {
            return Ok(out + "/" + name.trim_end_matches(':'));
        }
        // A directory's own list of names can be meant by its name, too.
        let cut = [":$i30:$index_allocation", "::$index_allocation"].iter().find_map(|end| {
            let at = name.len().checked_sub(end.len()).filter(|at| *at > 0)?;
            name.get(at..).filter(|e| e.eq_ignore_ascii_case(end)).map(|_| &name[..at])
        });
        is_directory |= cut.is_some() && is_last;
        let name = cut.unwrap_or(name);
        // Only the last can have a second part.
        let (file, more) = crate::streams::split(name).filter(|_| is_last).unwrap_or((name, ""));
        let is_wrong = |c: char| c < ' ' || "<>\"|?*:/".contains(c);
        if file.chars().chain(more.chars()).any(is_wrong) || name.ends_with(':') {
            return Err("ENONAME");
        }
        out = out + "/" + file;
        if !more.is_empty() {
            out = out + ":" + more;
        }
    }
    if out.is_empty() || is_directory {
        out += "/";
    }
    Ok(out)
}

/// What a path of which `File.getCanonicalPath` is asked leads to.
pub enum Canonical {
    Nul(String),
    /// On the disk, and whether it is said that it is a directory's by a last name that is nothing but points and blanks.
    Path(String, bool),
}

/// The path that `File.getCanonicalPath` looks for: that takes almost any letters in a name, but neither a second part
/// nor points at its end.
pub fn canonical(path: &str) -> Result<Canonical, Error> {
    let Tidy { names, is_directory } = tidy(path)?;
    if let Some(name) = names.last().filter(|n| is_nul(n)) {
        return Ok(Canonical::Nul(format!(r"\\.\{}", name.trim_end_matches(':'))));
    }
    if names.iter().any(|n| n.ends_with('.') || n.contains([':', '*', '?']) || n.contains(|c| c < ' ')) {
        return Err("ENONAME");
    }
    let ends = path.ends_with(['.', ' ']) && is_directory && !names.is_empty();
    Ok(Canonical::Path(names.iter().map(|n| format!("/{n}")).collect(), ends))
}

/// Does a name fit one that is looked for, in which `<` stands for any letters, `>` for any one, and `"` for a point?
/// `FindFirstFile` takes them so, as it does `*` and `?`.
pub fn fits(name: &str, asked: &str) -> bool {
    let Some(first) = asked.chars().next() else { return name.is_empty() };
    let (rest, mut left) = (&asked[first.len_utf8()..], name.chars());
    let next = left.next();
    match first {
        '<' => name.char_indices().map(|c| c.0).chain([name.len()]).any(|at| fits(&name[at..], rest)),
        '>' => fits(left.as_str(), rest),
        '"' if next.is_none() => fits("", rest),
        '"' => next == Some('.') && fits(left.as_str(), rest),
        c => next == Some(c) && fits(left.as_str(), rest),
    }
}

/// The names of eight letters and three that a directory's files have besides their own, for programs of old. In the order
/// in which the files got there. None for who has such a name already.
///
/// Known from what a Windows Server 2025 gave. Simple: a letter that isn't ASCII is left out.
pub fn short_names<'a>(names: &[&'a str]) -> Vec<(String, &'a str)> {
    let is_plain = |c: char| c.is_ascii_graphic() && !"+,;=[].".contains(c);
    let fits = |n: &str, most: usize| n.len() <= most && n.chars().all(is_plain);
    let is_short = |n: &str| match n.split_once('.') {
        None => fits(n, 8),
        Some((file, kind)) => !file.is_empty() && !kind.is_empty() && fits(file, 8) && fits(kind, 3),
    };
    let mut out: Vec<(String, &str)> = Vec::new();
    for name in names.iter().filter(|n| !is_short(n)) {
        let whole = name.trim_start_matches(['.', ' ']);
        let (file, kind) = whole.rsplit_once('.').unwrap_or((whole, ""));
        let tidy = |n: &str, most: usize| -> String {
            let kept = n.chars().filter(|c| c.is_ascii_graphic() && *c != '.');
            kept.map(|c| if is_plain(c) { c.to_ascii_uppercase() } else { '_' }).take(most).collect()
        };
        let (file, kind) = (tidy(file, 6), tidy(kind, 3));
        let end = if kind.is_empty() { kind } else { format!(".{kind}") };
        let sum = format!("{:04X}", sum(name));
        let hashed = format!("{}{sum}", &file[..file.len().min(2)]);
        // Four by number; then the sum over the whole name comes in.
        let first = if file.len() < 3 { &hashed } else { &file };
        let all = (1..5).map(|n| (first, n)).chain((1..10).map(|n| (&hashed, n)));
        let free = all
            .map(|(file, n)| format!("{file}~{n}{end}"))
            .find(|short| !names.iter().any(|n| n.eq_ignore_ascii_case(short)) && !out.iter().any(|o| o.0 == *short));
        out.extend(free.map(|short| (short, *name)));
    }
    out
}

/// The sum over a name that NTFS puts into its short one: four digits.
fn sum(name: &str) -> u16 {
    let sum = name.encode_utf16().fold(0u16, |sum, c| sum.wrapping_mul(0x25).wrapping_add(c));
    let times = (sum as u32).wrapping_mul(314_159_269);
    let size = if times >> 31 == 1 { times.wrapping_neg() } else { times };
    let whole = ((size as u64 * 1_152_921_497) >> 60) as u32;
    let left = size.wrapping_sub(whole.wrapping_mul(1_000_000_007)) as u16;
    // Its digits come from the last to the first.
    (left & 0xf000) >> 12 | (left & 0xf00) >> 4 | (left & 0xf0) << 4 | (left & 0xf) << 12
}

/// A path that doesn't say from where is meant from this directory.
pub fn from(directory: &str, path: &str) -> String {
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
pub fn parts(line: &str) -> Vec<(String, bool)> {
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
pub fn to_windows_path(path: &str) -> String {
    format!("C:{}", if path == "/" { "\\".into() } else { path.replace('/', "\\") })
}

/// A time in nanoseconds since 1970 as Windows keeps it: in tenths of a millionth of a second, since 1601.
pub fn file_time(nanos: i64) -> i64 {
    nanos.div_euclid(100) + 116_444_736_000_000_000
}

const ONLY_READ: u32 = 1;
const HIDDEN: u32 = 2;
const SYSTEM: u32 = 4;
pub const DIRECTORY: u32 = 0x10;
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
pub fn mode_of_link(to_directory: bool) -> u32 {
    0o777 | if to_directory { DIRECTORY << KEPT } else { 0 }
}

/// Where a link leads, as it is kept here: `C:\tmp\a` as `/tmp/a`.
pub fn to_disk_link(to: &str) -> Result<String, Error> {
    let is_whole = to.starts_with(['\\', '/']) || to.as_bytes().get(1) == Some(&b':');
    if is_whole {
        to_disk_path(to)
    } else {
        Ok(to.replace('\\', "/"))
    }
}

/// The same as Windows has it.
pub fn to_windows_link(to: &str) -> String {
    if to.starts_with('/') {
        to_windows_path(to)
    } else {
        to.replace('/', "\\")
    }
}

/// What `FSCTL_GET_REPARSE_POINT` says of a link: its kind, and the path in letters of two bytes, once to be followed and
/// once to be shown.
pub fn link_data(to: &str) -> Vec<u8> {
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
pub fn attributes(mode: i64) -> u32 {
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
pub fn with_attributes(mode: u32, is_directory: bool, a: u32) -> u32 {
    let (rights, all) = (mode & 0o777, a & (HIDDEN | SYSTEM | TO_ARCHIVE));
    if is_directory {
        return rights | (all | a & ONLY_READ) << KEPT;
    }
    let rights = if a & ONLY_READ == 0 { rights | 0o222 } else { rights & !0o222 };
    rights | (all ^ TO_ARCHIVE) << KEPT
}

/// Hidden, or the system's.
pub fn is_hidden(mode: u32) -> bool {
    mode >> KEPT & (HIDDEN | SYSTEM) != 0
}

/// How `GetFileInformationByHandle` and its like lay out what `Stat` says of a file: mode, number, names, size, time.
pub enum Layout {
    /// WIN32_FILE_ATTRIBUTE_DATA.
    ByPath,
    /// The beginning of WIN32_FIND_DATA.
    Found,
    ByHandle,
}

pub fn laid_out(stat: &[i64], layout: Layout) -> Vec<u8> {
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
pub const TEMPORARY: &str = "/Users/user/AppData/Local/Temp";

/// The disk's number.
pub const VOLUME: u32 = 0x0C0C_0C0C;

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
            (r"\tmp\..\a", Ok("/a")),
            // What a real Windows Server 2025 did, by File and Files of a JDK 21.
            (r"C:\none\..\a", Ok("/a")),
            (r"\a.txt\.", Ok("/a.txt")),
            (r"\..\..\a", Ok("/a")),
            (r"\sub.\a", Ok("/sub/a")),
            (r"\sub...\a", Ok("/sub.../a")),
            (r"\sub \a", Ok("/sub /a")),
            (r"\sub\...", Ok("/sub/")),
            (r"\sub::$Index_Allocation\a", Ok("/sub/a")),
            (r"\sub:$I30:$INDEX_ALLOCATION", Ok("/sub/")),
            (r"\sub\nul:", Ok("/sub/nul")),
            (r"\\localhost\C$\a", Ok("/a")),
            (r"D:\a", Err("ENOTDIR")),
            (r"C:\a*b", Err("ENONAME")),
            (r"\\server\share", Err("ENOSHARE")),
        ] {
            assert_eq!(to_disk_path(path), there.map(String::from), "{path}");
        }
        assert_eq!((to_windows_path("/tmp/a"), to_windows_path("/")), (r"C:\tmp\a".into(), r"C:\".into()));
    }

    #[test]
    fn short_names_are_as_a_windows_server_2025_gave_them() {
        let names = [
            "longer-name.html",
            "longer-name2.html",
            "longer-name3.html",
            "longer-name4.html",
            "longer-name5.html",
            "longer-name6.html",
            "a.b.c",
            "x.properties",
            "中文.txt",
            "café.txt",
            ".git",
            "..leading",
            "a+b,c;d=e[f].txt",
            "a~b.html",
            "noextension-at-all",
            "short.html",
            "trailing~1",
            "two.dots.txt",
            "with space.txt",
            "web.config",
            "id_rsa",
            "Mixed.Txt",
            "WEB-INF",
            "~a",
            "12345678.123",
            "123456789.123",
        ];
        let short: Vec<_> = short_names(&names).into_iter().map(|n| n.0).collect();
        let real = "LONGER~1.HTM LONGER~2.HTM LONGER~3.HTM LONGER~4.HTM LO5964~1.HTM LO22EF~1.HTM AB6162~1.C X58BF~1.PRO \
                    695F~1.TXT CAF~1.TXT GIT~1 LEADIN~1 A_B_C_~1.TXT A~B~1.HTM NOEXTE~1 SHORT~1.HTM TRAILI~1 TWODOT~1.TXT \
                    WITHSP~1.TXT WEB~1.CON 123456~1.123";
        assert_eq!(short.join(" "), real);
    }

    #[test]
    fn some_letters_stand_for_others_where_a_name_is_looked_for() {
        assert!(fits("sample.txt", "sample.<") && fits("sample.txt", "s>mple\"txt") && fits("sample", "sample\""));
        assert!(!fits("sample.txt", "sample\".txt") && !fits("sample.txt", "sample.>"));
    }

    #[test]
    fn a_time_is_kept_in_tenths_of_a_millionth_of_a_second() {
        assert_eq!(file_time(1_234_567_899), 116_444_736_000_000_000 + 12_345_678);
        assert_eq!(file_time(0), 116_444_736_000_000_000);
    }
}
