//! Where the fields of an object are, as HotSpot 21 places them (with references and class pointers of 4 bytes): in
//! the order of their sizes, and first into the gaps that the classes above left. Programs measure it with Unsafe.

use crate::jvm::version::Version;
pub use crate::memory::width::Width;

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
        "java/lang/Class" if version.fills_classes => &[(8, false), (8, false), (4, false), (4, false), (4, true)],
        "jdk/internal/reflect/ConstantPool" if version.hides_a_pools_class => &[(4, true)],
        "java/lang/invoke/ResolvedMethodName" if version.fills_classes => &[(8, false)],
        "java/lang/Class" => &[(8, false), (8, false), (4, false), (4, false), (4, true), (4, true), (4, true)],
        "java/lang/Thread" => &[(8, false), (4, false), (2, false), (1, false)],
        "java/lang/invoke/CallSite" => &[(8, false), (8, false)],
        "java/lang/VirtualThread" if version.fills_classes => &[(8, false)],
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
    /// Where padding ended last, if a gap right behind it stays empty.
    padded: Option<u32>,
    /// See `Release::fills_behind_padding`.
    fills: bool,
}

impl Blocks {
    /// What comes behind it uses no gap before it.
    fn pad(&mut self) {
        self.gaps.clear();
        self.end += PADDING;
        self.padded = (!self.fills).then_some(self.end);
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
        if at > self.end && self.padded != Some(self.end) {
            self.gaps.push((self.end, at - self.end));
        }
        self.end = at + size;
        at
    }
}

/// `above`: where the fields of the classes above are and how long each is. `apart`: the class itself is `@Contended`,
/// or the one above has something that is. `joins`: references come first. `fills`: see `Release`.
pub(crate) fn place(
    above: &[(u32, u32)],
    from: u32,
    wanted: &[Wanted],
    apart: bool,
    above_apart: bool,
    joins: bool,
    fills: bool,
) -> Placed {
    let mut blocks = Blocks { gaps: Vec::new(), end: from, padded: None, fills };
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
    if above_apart {
        // Nothing here is near the last one above, on any version.
        blocks.pad();
        blocks.padded = Some(blocks.end);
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

#[cfg(test)]
mod tests {
    use super::*;

    /// A long behind a header of 12 bytes, and an int and a long in a group of their own.
    fn places(fills: bool) -> Vec<u32> {
        let of = |size, group: Option<&str>| Wanted { size, reference: false, contended: group.map(Into::into) };
        let wanted = [of(8, None), of(4, None), of(1, None), of(8, Some("g")), of(4, Some("g"))];
        place(&[], 12, &wanted, false, false, false, fills).at
    }

    #[test]
    fn fields_kept_apart_use_no_gap_before_their_padding_and_one_behind_it_only_since_28() {
        assert_eq!(places(false), [16, 12, 24, 160, 168]);
        assert_eq!(places(true), [16, 12, 24, 160, 156]);
        // The gap that a short field leaves in front of a reference isn't for a short field that is kept apart.
        let of = |size, reference, group: Option<&str>| Wanted { size, reference, contended: group.map(Into::into) };
        let wanted = [of(1, false, None), of(4, true, None), of(1, false, Some("g"))];
        assert_eq!(place(&[], 12, &wanted, false, false, false, false).at, [12, 16, 148]);
    }

    #[test]
    fn fields_below_a_class_that_is_kept_apart_are_as_far_from_its_last_one() {
        let of = |size| Wanted { size, reference: false, contended: None };
        let above = [(136, 8), (144, 4), (148, 4), (280, 4)];
        for fills in [false, true] {
            assert_eq!(place(&above[..3], 8, &[of(4)], false, true, false, fills).at, [280]);
            assert_eq!(place(&above, 8, &[of(1), of(8)], false, true, false, fills).at, [424, 416]);
        }
    }
}
