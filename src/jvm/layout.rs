//! Where the fields of an object are, as HotSpot 21 places them (with references and class pointers of 4 bytes): in
//! the order of their sizes, and first into the gaps that the classes above left. Programs measure it with Unsafe.

use crate::jvm::version::Version;
use crate::os::mapped;
use serde::{Deserialize, Serialize};

/// How long an address is: that of a JVM for processors with 64 bits, or with 32.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Width {
    #[default]
    Bits64,
    Bits32,
}

impl Width {
    /// What is before an object's fields: its mark, as long as an address, and its class, 4 bytes.
    pub(crate) fn header(self) -> u32 {
        match self {
            Width::Bits64 => 12,
            Width::Bits32 => 8,
        }
    }

    /// How many bytes an address has. References have 4 with either.
    pub(crate) fn address(self) -> i64 {
        match self {
            Width::Bits64 => 8,
            Width::Bits32 => 4,
        }
    }

    /// Where the addresses of mapped files begin.
    pub(crate) fn files(self) -> u64 {
        match self {
            Width::Bits64 => mapped::FILES,
            Width::Bits32 => mapped::FILES_32,
        }
    }

    /// What is before an array's elements, each so long: that, and its length, 4 bytes. Elements of 8 bytes begin at a
    /// multiple of that.
    pub(crate) fn before(self, each: u8) -> u32 {
        (self.header() + 4).next_multiple_of(each as u32)
    }
}

/// What the JVM keeps before memory outside the heap, and before a class's static fields.
pub(crate) const OUTSIDE: u32 = 16;
/// What keeps `@Contended` fields off the cache lines of others, on both sides.
const PADDING: u32 = 128;

pub(crate) struct Placed {
    /// In the order they were given.
    pub at: Vec<u32>,
    /// Of the whole object.
    pub size: u32,
}

pub(crate) struct Wanted {
    pub size: u32,
    pub reference: bool,
    /// The group whose fields may be neighbours; an empty name is a group for each.
    pub contended: Option<String>,
}

/// The fields that HotSpot adds to some classes for itself, after their own: how long, and which are references.
pub(crate) fn hidden(class: &str, version: Version, width: Width) -> Vec<(u32, bool)> {
    // Those of 8 bytes are addresses, but for a CallSite's second, which is a count.
    let short = |i: usize, size: u32| if (class, i) == ("java/lang/invoke/CallSite", 1) { size } else { size.min(4) };
    let all = hidden_of_64_bits(class, version).iter().enumerate();
    all.map(|(i, h)| if width == Width::Bits32 { (short(i, h.0), h.1) } else { *h }).collect()
}

fn hidden_of_64_bits(class: &str, version: Version) -> &'static [(u32, bool)] {
    match class {
        "java/lang/Class" if version.fills_classes() => &[(8, false), (8, false), (4, false), (4, false), (4, true)],
        "java/lang/invoke/ResolvedMethodName" if version.fills_classes() => &[(8, false)],
        "java/lang/Class" => &[(8, false), (8, false), (4, false), (4, false), (4, true), (4, true), (4, true)],
        "java/lang/Thread" => &[(8, false), (4, false), (2, false), (1, false)],
        "java/lang/invoke/CallSite" => &[(8, false), (8, false)],
        "java/lang/VirtualThread" if version.fills_classes() => &[(8, false)],
        "java/lang/ClassLoader"
        | "java/lang/Module"
        | "java/lang/invoke/MemberName"
        | "java/lang/invoke/ResolvedMethodName" => &[(8, false)],
        "java/lang/StackFrameInfo" => &[(2, false)],
        "java/lang/String" | "java/lang/InternalError" => &[(1, false)],
        "jdk/internal/vm/StackChunk" => &[(8, false), (4, false), (1, false), (4, true)],
        _ => &[],
    }
}

struct Blocks {
    /// The gaps, from the front: where, and how long.
    gaps: Vec<(u32, u32)>,
    end: u32,
    /// Where padding ended last: a gap right behind it stays empty.
    padded: u32,
}

impl Blocks {
    fn pad(&mut self) {
        self.end += PADDING;
        self.padded = self.end;
    }

    fn add(&mut self, size: u32) -> u32 {
        let over = |at: u32| at.next_multiple_of(size) - at;
        // The smallest gap that has room; of two that are as small the later.
        let fits = self.gaps.iter().enumerate().rev().filter(|(_, g)| g.1 >= size + over(g.0));
        if let Some(i) = fits.min_by_key(|(_, g)| g.1).map(|f| f.0) {
            let (from, long) = self.gaps.remove(i);
            let at = from + over(from);
            let left = [(from, at - from), (at + size, from + long - at - size)];
            self.gaps.splice(i..i, left.into_iter().filter(|g| g.1 > 0));
            return at;
        }
        let at = self.end + over(self.end);
        if at > self.end && self.end != self.padded {
            self.gaps.push((self.end, at - self.end));
        }
        self.end = at + size;
        at
    }
}

/// `above`: where the fields of the classes above are and how long each is. `apart`: the class itself is `@Contended`,
/// or the one above has something that is. `joins`: references come first.
pub(crate) fn place(
    above: &[(u32, u32)],
    from: u32,
    wanted: &[Wanted],
    apart: bool,
    above_apart: bool,
    joins: bool,
) -> Placed {
    let mut blocks = Blocks { gaps: Vec::new(), end: from, padded: 0 };
    let mut above = above.to_vec();
    above.sort_unstable();
    for (at, size) in above {
        if at > blocks.end {
            blocks.gaps.push((blocks.end, at - blocks.end));
        }
        blocks.end = at + size;
    }
    if apart || above_apart {
        blocks.gaps.clear();
    }
    if apart {
        blocks.pad();
    }
    let mut at = vec![0; wanted.len()];
    let mut groups: Vec<(Option<&str>, Vec<usize>)> = vec![(None, Vec::new())];
    for (i, w) in wanted.iter().enumerate() {
        let name = w.contended.as_deref();
        match groups.iter_mut().find(|g| g.0 == name && name != Some("")) {
            Some(g) => g.1.push(i),
            None => groups.push((name, vec![i])),
        }
    }
    for (name, fields) in &groups {
        if name.is_some() {
            blocks.pad();
        }
        // Numbers of 4 bytes and more, the longest first; then the shorter ones; then references.
        let rank = |i: usize| match &wanted[i] {
            w if w.reference && joins && name.is_none() => 0,
            w if w.reference => 10,
            w => 9 - w.size,
        };
        let mut fields = fields.clone();
        fields.sort_by_key(|i| rank(*i));
        for i in fields {
            at[i] = blocks.add(wanted[i].size);
        }
    }
    if apart || groups.len() > 1 {
        blocks.end += PADDING;
    }
    Placed { at, size: blocks.end.next_multiple_of(8) }
}
