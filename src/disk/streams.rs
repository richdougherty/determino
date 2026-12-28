//! On Windows a file or directory can have more contents than its own, by names: `file:name`. Java keeps the attributes there
//! that a program gives a file, and Windows where a file was downloaded from.
//!
//! Each is a file here, that has no name in a directory but hangs from the other. So it is opened, shared, locked, read
//! and measured as any is. It goes with the last name of the other.
//!
//! Known from Microsoft's pages; and a real Windows 11 made `a` for `new FileOutputStream("a:b")`. Simple: writing to
//! one doesn't change the other's time.

use crate::disk::{letters, Disk, Node};
use crate::os::system::System;

/// `a:b`, `a:b:$DATA` and `a::$DATA`: the file's name, and the other's if it isn't the file's own contents.
pub(crate) fn split(name: &str) -> Option<(&str, &str)> {
    let (file, of) = name.split_once(':')?;
    let of = match of.split_once(':') {
        None => of,
        Some((of, kind)) => kind.eq_ignore_ascii_case("$DATA").then_some(of)?,
    };
    (!file.is_empty()).then_some((file, of))
}

impl Disk {
    /// The two parts of a name that has two.
    pub(super) fn stream<'a>(&self, name: &'a str) -> Option<(&'a str, &'a str)> {
        split(name).filter(|_| self.system == System::Windows)
    }

    pub(super) fn stream_of(&self, n: Node, name: &str) -> Option<Node> {
        let same = |k: &&String| letters::large(k) == letters::large(name);
        let all = &self.nodes.get(&n)?.streams;
        all.keys().find(same).map(|k| all[k])
    }

    pub(super) fn point_stream(&mut self, n: Node, name: &str, to: Option<Node>) {
        let Some(file) = self.nodes.get_mut(&n) else { return };
        match to {
            Some(to) => _ = file.streams.insert(name.into(), to),
            None => file.streams.retain(|k, _| letters::large(k) != letters::large(name)),
        }
    }

    /// The files that hang from this one.
    pub fn streams(&self, n: Node) -> impl Iterator<Item = Node> + '_ {
        self.nodes.get(&n).into_iter().flat_map(|f| f.streams.values().copied())
    }

    /// As `FindFirstStream` tells of them: the contents first, if it has any of its own; the others by their names' order.
    pub fn stream_names(&self, n: Node) -> Vec<String> {
        let Some(file) = self.nodes.get(&n) else { return Vec::new() };
        let mut names: Vec<_> = file.streams.keys().map(|k| format!(":{k}:$DATA")).collect();
        names.sort_by_cached_key(|n| letters::large(n));
        if self.directory(n).is_none() {
            names.insert(0, "::$DATA".into());
        }
        names
    }

    /// A copy has them too.
    pub fn copy_streams(&mut self, n: Node, to: Node, now: i64) {
        let Some(file) = self.nodes.get(&n) else { return };
        for (name, of) in file.streams.clone() {
            let bytes = self.bytes(&crate::disk::Place::Node(of)).unwrap_or_default().to_vec();
            let mode = self.nodes[&of].mode;
            let new = self.new_stream(to, &name, mode, now);
            self.write(new, 0, &bytes, now);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::disk::Place;

    /// The journal holds a stream's name, its size and that it goes, as any file's.
    #[test]
    fn a_stream_that_was_synced_is_there_after_a_power_failure_with_ext4s_rules() {
        let mut d = Disk { system: System::Windows, ..Disk::default() };
        d.with_ext4(4096);
        for name in ["a:safe", "a:gone", "a:late"] {
            let n = d.make((crate::disk::ROOT, name), false, 0o644, 0);
            d.write(n, 0, b"123", 0);
            if name != "a:late" {
                d.resize(n, 2, 0);
                d.sync(n, false);
            }
        }
        d.unlink((crate::disk::ROOT, "A:GONE"), false, 0).unwrap();
        let Ok(Place::Node(a)) = d.find("/a") else { panic!("no file") };
        d.sync(a, false);
        d.power_fail();
        assert_eq!(d.find("/a:safe").and_then(|s| d.bytes(&s).map(<[u8]>::to_vec)), Ok(b"12".to_vec()));
        assert_eq!(d.stream_names(a), ["::$DATA", ":late:$DATA", ":safe:$DATA"]);
        let Ok(late) = d.find("/a:late") else { panic!("its name was safe with the file's") };
        assert_eq!(d.bytes(&late).unwrap(), b"");
    }
}
