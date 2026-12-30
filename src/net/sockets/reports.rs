//! What Windows keeps of what happened in a directory, for who asks next. How it comes to know is in
//! `os/directory_changes.rs`.

use crate::disk::Node;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// What is kept for one open directory.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Reports {
    pub directory: Node,
    /// Of what is in directories below, too.
    pub tree: bool,
    pub room: usize,
    pub events: VecDeque<(u32, String)>,
    /// There were too many.
    pub lost: bool,
    /// The directory was deleted.
    pub gone: bool,
}

/// How long an event is without its name: where the next begins, what, and how long the name is.
const HEAD: usize = 12;

fn size(name: &str) -> usize {
    (HEAD + 2 * name.encode_utf16().count()).next_multiple_of(4)
}

impl Reports {
    pub(crate) fn push(&mut self, what: u32, name: String) {
        let all: usize = self.events.iter().map(|e| size(&e.1)).sum();
        if self.lost || all + size(&name) > self.room {
            self.events.clear();
            self.lost = true;
        } else {
            self.events.push_back((what, name));
        }
    }

    /// All that there is to tell. None: nothing.
    pub(crate) fn read(&mut self, room: usize) -> Option<Vec<u8>> {
        let all: usize = self.events.iter().map(|e| size(&e.1)).sum();
        if std::mem::take(&mut self.lost) || all > room {
            self.events.clear();
            return Some(Vec::new());
        }
        let mut out = Vec::new();
        while let Some((what, name)) = self.events.pop_front() {
            let next = if self.events.is_empty() { 0 } else { size(&name) };
            let letters: Vec<u8> = name.encode_utf16().flat_map(u16::to_le_bytes).collect();
            for n in [next as u32, what, letters.len() as u32] {
                out.extend(n.to_le_bytes());
            }
            out.extend(letters);
            out.resize(out.len().next_multiple_of(4), 0);
        }
        (!out.is_empty()).then_some(out)
    }
}
