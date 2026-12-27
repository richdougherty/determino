//! What a program says of a file beside its contents, by names: Linux's extended attributes, and macOS's. They are kept and
//! made safe as a file's mode is.

use crate::disk::{Change, Disk, Error, File, Node};

/// By their names as the system has them, on Linux with `user.` before; the first that was made stands first.
pub type Attributes = Vec<(String, Vec<u8>)>;

/// The most bytes of one on Linux.
const MOST: usize = 65_536;
/// btrfs keeps one, with its name, in a leaf of its trees, of 16 KB.
const LEAF: usize = 16_228;
/// ext4 has room for all of a file's in its inode, if that has 256 bytes, and in one block of 4096.
const INODE: usize = 88;
const BLOCK: usize = 4060;

/// Is there room on an ext4 for all of these? Simple: they are placed in the order in which they were made.
fn fit(all: &Attributes) -> bool {
    let (mut inode, mut block) = (INODE, BLOCK);
    all.iter().all(|(name, value)| {
        let name = name.split_once('.').map_or(&name[..], |n| n.1);
        let takes = 16 + name.len().next_multiple_of(4) + value.len().next_multiple_of(4);
        let place = if takes <= inode { &mut inode } else { &mut block };
        let is_room = takes <= *place;
        *place = place.saturating_sub(takes);
        is_room
    })
}

impl File {
    pub fn attribute(&self, name: &str) -> Option<&Vec<u8>> {
        self.attributes.iter().find(|a| a.0 == name).map(|a| &a.1)
    }
}

impl Disk {
    /// Sets one of a file's, or takes it away.
    pub fn set_attribute(&mut self, n: Node, name: &str, value: Option<Vec<u8>>) -> Result<(), Error> {
        let is_linux = self.system == crate::os::system::System::Linux;
        let mut all = self.nodes[&n].attributes.clone();
        let there = all.iter().position(|a| a.0 == name);
        match (there, value) {
            (None, None) => return Err(if is_linux { "ENODATA" } else { "ENOATTR" }),
            (Some(i), None) => _ = all.remove(i),
            (_, Some(v)) if is_linux && v.len() > MOST => return Err("E2BIG"),
            (_, Some(_)) if name.is_empty() || is_linux && name == "user." => return Err("EINVAL"),
            (_, Some(v)) if self.btrfs.is_some() && name.len() + v.len() > LEAF => return Err("ENOSPC"),
            (Some(i), Some(v)) => all[i].1 = v,
            (None, Some(v)) => {
                // macOS tells of them by their names' order.
                let i = all.iter().position(|a| !is_linux && a.0[..] > *name).unwrap_or(all.len());
                all.insert(i, (name.into(), v));
            }
        }
        if self.ext4.is_some() && !fit(&all) {
            return Err("ENOSPC");
        }
        self.has_attributes(n, all);
        Ok(())
    }

    pub(super) fn has_attributes(&mut self, n: Node, all: Attributes) {
        self.nodes.get_mut(&n).expect("it is there").attributes = all.clone();
        self.journal(n, Change::Attributes(all));
        if let Some(b) = &mut self.btrfs {
            b.mode_changed(n);
        }
    }
}
