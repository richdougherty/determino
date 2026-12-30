//! Libraries with native methods that a script plays: see `src/drive/native_calls.rs`.

use crate::jvm::instructions::Ins;
use crate::jvm::link::NATIVE;
use crate::jvm::native_memory::Site;
use crate::jvm::{Element, Jvm, Kind, Stop, Thread, Trouble};
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Libraries {
    /// As `System.loadLibrary` names them, or patterns of a file's name with `*` in them.
    pub names: Vec<String>,
    /// The program loaded one. From there on the script has its native methods.
    pub is_loaded: bool,
}

impl Libraries {
    pub fn is_empty(&self) -> bool {
        self.names.is_empty()
    }
}

/// Whether a text is as a pattern says, where `*` stands for anything.
fn is_like(text: &str, pattern: &str) -> bool {
    let Some((first, rest)) = pattern.split_once('*') else { return text == pattern };
    let Some(left) = text.strip_prefix(first) else { return false };
    left.char_indices().map(|c| c.0).chain([left.len()]).any(|i| is_like(&left[i..], rest))
}

impl Jvm {
    /// From now on a script plays the native methods of a library of this name.
    pub fn plays_library(&mut self, name: &str) {
        if !self.libraries.names.iter().any(|n| n == name) {
            self.libraries.names.push(name.into());
        }
        // Whoever called one before was told that no library has it.
        for id in 0..self.methods.len() {
            let m = &self.methods[id];
            if m.flags & NATIVE != 0 && m.member.is_some() && !m.code.is_empty() && !self.is_jdks(m.class) {
                self.methods[id].code.clear();
            }
        }
    }

    /// A new array for so many bytes: it, and where the first is. None: the class isn't there yet.
    pub fn new_bytes(&mut self, count: u32) -> Option<(i64, u64)> {
        let class = self.known("[B").ok()?;
        let array = self.make_array(class, count);
        Some((array, self.bytes_of(array)))
    }

    /// Where the first element of this array is, how many bytes each has, and how many there are.
    pub fn array_at(&self, reference: i64) -> Option<(u64, u8, u32)> {
        let object = self.objects.get(self.object_number(reference)? as usize)?;
        let Kind::Array(count) = object.kind else { return None };
        let of = self.classes[object.class as usize].name.strip_prefix('[')?.to_string();
        let each = Element::of(&of);
        Some((reference as u64 + self.first(each), each.size(), count))
    }

    /// The code of a library allocates a block.
    pub fn allocates_in_native(&mut self, size: u64, by: Site) -> Result<i64, Stop> {
        match self.addresses(size) {
            Err(Trouble::Stop(s)) => Err(s),
            _ => Ok(self.allocates_native(size, by)),
        }
    }

    /// It frees one, which is no error.
    pub fn frees_in_native(&mut self, at: u64, by: Site) {
        self.frees_native(at, by);
    }

    /// The native method that this thread is in throws a new exception.
    pub fn throws_from_native(
        &mut self,
        thread: &mut Thread,
        class: &str,
        message: Option<String>,
    ) -> Result<(), Stop> {
        let method = thread.frames.last().expect("it is in one").method;
        let throw = self.thrower_for(method, class, message);
        match thread.call(self, throw) {
            Err(Trouble::Stop(s)) => Err(s),
            _ => Ok(()),
        }
    }

    /// The program loads a library from a file of this name.
    pub(crate) fn loads_library(&mut self, file: &str) -> bool {
        let (begins, ends) = (self.system.library_begins(), self.system.library_ends());
        let short = file.strip_prefix(begins).and_then(|f| f.strip_suffix(ends)).unwrap_or(file);
        let is = self.libraries.names.iter().any(|n| is_like(short, n) || is_like(file, n));
        self.libraries.is_loaded |= is;
        is
    }

    /// Whether a thread that stands there waits for the script to do a native method.
    pub fn is_played(&self, i: Ins) -> bool {
        i == Ins::Native && self.libraries.is_loaded
    }
}

#[cfg(test)]
mod tests {
    use super::is_like;

    #[test]
    fn a_star_in_a_librarys_name_stands_for_anything() {
        assert!(is_like("store", "store") && is_like("store123", "store*") && is_like("a-store-x64", "*store*64"));
        assert!(!is_like("stores", "store") && !is_like("sto", "store*") && !is_like("a-store-x86", "*store*64"));
    }
}
