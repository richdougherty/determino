//! ext4 on its way to the disk: a journal of changes, and pages of contents beside it.

use super::*;
use crate::attributes::Attributes;
use determino_base::shared::Shared;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// What Linux keeps to tell of it: how often it happened, and whether anybody has been told of the last time.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(super) struct Refused {
    pub(super) times: u32,
    pub(super) told: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Ext4 {
    /// Bytes in a page, and in a block of the disk.
    pub page: usize,
    /// What the kernel knows of each file, beside what programs see.
    pub(super) kept: Shared<BTreeMap<Node, Kept>>,
    /// What isn't safe yet, the oldest first.
    pub(super) journal: Vec<Entry>,
    /// Contents that arrived, in places of which the journal doesn't say yet that there is anything in them.
    pub(super) arrived: BTreeMap<u32, (Node, u32, Vec<u8>)>,
    pub(super) count: u32,
    /// What is safe.
    pub(super) files: Shared<BTreeMap<Node, Safe>>,
    pub(super) blocks: BTreeMap<Node, Shared<BTreeMap<u32, Vec<u8>>>>,
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(super) struct Kept {
    /// The size that the journal has been told.
    pub(super) size: usize,
    /// Pages that have a place with something in it.
    pub(super) placed: BTreeSet<u32>,
    /// Those whose first contents the drive refused. The kernel takes the place for one with something in it, and writes
    /// there, but it still reads as noughts once the page is no longer in memory, until the file is cut before it.
    pub(super) lost: BTreeSet<u32>,
    pub(super) pages: BTreeMap<u32, Page>,
    /// It was cut to nothing: who closes it first sends its pages off.
    pub(super) cut: bool,
}

/// A page that isn't on the disk as it is in memory.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) enum Page {
    /// It has no place yet.
    Delayed,
    /// It has one, new, and is on its way.
    Sent,
    /// Its place is one with something in it.
    Written,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Entry {
    pub(super) of: Node,
    pub(super) change: Change,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) enum Change {
    /// A new file under a name. If it is a link its contents are there with it.
    New {
        directory: bool,
        size: usize,
        name: (Node, String),
        mode: u32,
        #[serde(default, skip_serializing_if = "Owner::is_root")]
        owner: Owner,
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
    Owner(Owner),
    Attributes(Attributes),
    /// There is something in this place now: what arrived under this number.
    Placed(u32, u32),
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Safe {
    /// A directory's names.
    pub(super) names: Option<BTreeMap<String, Node>>,
    pub(super) streams: BTreeMap<String, Node>,
    pub(super) size: usize,
    pub(super) mode: u32,
    #[serde(default, skip_serializing_if = "Owner::is_root")]
    pub(super) owner: Owner,
    pub(super) changed: i64,
    pub(super) attributes: Attributes,
}

/// What a drive writes whole or not at all.
pub(super) const SECTOR: usize = 512;

impl Ext4 {
    /// The file was made just now, with these contents.
    pub(super) fn has_with_it(&mut self, n: Node, bytes: &[u8]) {
        if let Some(Change::New { size, .. }) = self.journal.last_mut().map(|e| &mut e.change) {
            *size = bytes.len();
        }
        let pages: BTreeMap<_, _> = (0..).zip(bytes.chunks(self.page).map(|b| b.to_vec())).collect();
        self.kept.insert(n, Kept { size: bytes.len(), placed: pages.keys().copied().collect(), ..Kept::default() });
        self.blocks.insert(n, pages.into());
    }

    pub(super) fn commit(&mut self, Entry { of, change }: Entry) {
        // Gives what had the name before.
        let point = |files: &mut BTreeMap<Node, Safe>, d: &Node, name: String, to: Option<Node>| {
            let d = files.get_mut(d)?;
            match (d.names.as_mut(), to) {
                (Some(names), Some(n)) => names.insert(name, n),
                (Some(names), None) => names.remove(&name),
                (None, Some(n)) => d.streams.insert(name, n),
                (None, None) => {
                    d.streams.retain(|k, _| letters::large(k) != letters::large(&name));
                    None
                }
            }
        };
        match change {
            Change::New { directory, size, name, mode, owner, changed } => {
                self.files.insert(
                    of,
                    Safe {
                        names: directory.then(BTreeMap::new),
                        streams: BTreeMap::new(),
                        size,
                        mode,
                        owner,
                        changed,
                        attributes: vec![],
                    },
                );
                point(&mut self.files, &name.0, name.1, Some(of));
            }
            Change::Names(names) => {
                let mut before = vec![];
                for (d, name, to) in names {
                    before.extend(point(&mut self.files, &d, name, to));
                }
                // What has no name in what is safe is gone after a failure, and nothing gives it one again.
                for n in before {
                    let is_it = |f: &Safe| {
                        f.names.iter().flat_map(|d| d.values()).chain(f.streams.values()).any(|other| *other == n)
                    };
                    if !self.files.values().any(is_it) {
                        self.files.remove(&n);
                        self.blocks.remove(&n);
                    }
                }
            }
            Change::Size { size, changed } | Change::Cut { size, changed } => {
                let Some(f) = self.files.get_mut(&of) else { return };
                if size < f.size {
                    let keep = size.div_ceil(self.page) as u32;
                    self.blocks.entry(of).or_default().retain(|p, _| *p < keep);
                }
                (f.size, f.changed) = (size, changed);
            }
            Change::Mode(mode) => _ = self.files.get_mut(&of).map(|f| f.mode = mode),
            Change::Owner(owner) => _ = self.files.get_mut(&of).map(|f| f.owner = owner),
            Change::Attributes(all) => _ = self.files.get_mut(&of).map(|f| f.attributes = all),
            Change::Placed(p, count) => {
                let arrived = self.arrived.remove(&count).filter(|a| self.files.contains_key(&a.0));
                if let Some((n, _, bytes)) = arrived {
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
