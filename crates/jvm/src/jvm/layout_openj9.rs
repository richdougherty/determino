//! Where the fields of an object are, as OpenJ9 places them, with references and class pointers of 4 bytes: first those of 8 bytes,
//! then references, then all others, each of which has 4 bytes, also a boolean. What the JVM adds to a class for itself is
//! behind the class's own of the same kind. An object ends at a multiple of 8, and a class below begins with what was left there.
//!
//! Before the fields is only the class pointer. The word of the monitor is one of the fields that the JVM adds: that of
//! `java.lang.Object`, or, below a class that shall have none, one of the first class that shall.

use crate::jvm::version::Version;
use crate::jvm::ClassLibrary;

/// The class pointer.
pub(crate) const HEADER: u32 = 4;
/// No object is smaller.
pub(crate) const SMALLEST: u32 = 16;
/// The classes that OpenJ9's own options say have no word for a monitor: a table has theirs, as those of arrays.
const WITHOUT_LOCK_WORD: [&str; 4] =
    ["java/lang/String", "java/util/Hashtable$Entry", "java/lang/invoke/MethodType", "java/lang/invoke/MethodHandle"];

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum Fits {
    Double,
    Reference,
    Single,
}

/// What the class above leaves.
#[derive(Clone, Copy, Default)]
pub(crate) struct Above {
    /// Of an object of it.
    pub size: u32,
    /// Where 4 bytes at its end are free, or 0.
    pub free: u32,
    pub has_lock_word: bool,
    pub has_finalizer_link: bool,
    /// It is `java.lang.Object`.
    pub is_first: bool,
}

#[derive(Default)]
pub(crate) struct Placed {
    /// The class's own, in the order they were given, and `more`.
    pub at: Vec<u32>,
    pub hidden: Vec<u32>,
    pub size: u32,
    pub free: u32,
    pub has_lock_word: bool,
    pub has_finalizer_link: bool,
}

/// What OpenJ9 adds to a class, the last that it asks for first.
pub(crate) fn hidden(class: &str, version: Version, classes: ClassLibrary) -> &'static [Fits] {
    use Fits::*;
    let links_references = match classes {
        ClassLibrary::Semeru => true,
        ClassLibrary::OpenJdk | ClassLibrary::Android => false,
    };
    match class {
        "java/lang/Module" => &[Double],
        "java/lang/invoke/MemberName" => &[Double, Double],
        "java/lang/invoke/MutableCallSite" => &[Double],
        "java/lang/invoke/MethodHandle" => &[Reference],
        "java/lang/Thread" if version.threads_hold_their_state => &[Single],
        "java/lang/Thread" => &[Single, Double, Double],
        "java/lang/VirtualThread" => &[Double],
        "jdk/internal/foreign/MemorySessionImpl" if version.links_memory_sessions => &[Double],
        "java/util/concurrent/locks/AbstractOwnableSynchronizer" | "jdk/internal/vm/Continuation" => &[Single],
        "java/lang/ref/Reference" if links_references => &[Single],
        // Only in HotSpot's library, with which there is no real OpenJ9.
        "java/lang/invoke/ResolvedMethodName" => &[Double],
        _ => &[],
    }
}

/// `line`: how long a cache line is, if the class is `@Contended`: then its fields are on lines of their own. For single fields OpenJ9
/// doesn't heed that.
pub(crate) fn place(
    class: &str,
    above: Option<Above>,
    own: &[Fits],
    more: &[Fits],
    finalizes: bool,
    line: Option<u32>,
) -> Placed {
    let above = above.unwrap_or(Above { size: HEADER, ..Above::default() });
    let (mut start, mut free) = (above.size, above.free);
    let has_none = WITHOUT_LOCK_WORD.contains(&class);
    let has_lock_word = above.has_lock_word && !(above.is_first && has_none);
    if above.has_lock_word && !has_lock_word {
        // Without that of `java.lang.Object`.
        start -= 4;
    }
    let mut hidden = vec![];
    if !has_lock_word && !has_none {
        hidden.push(Fits::Single);
    }
    if finalizes && !above.has_finalizer_link {
        hidden.push(Fits::Single);
    }
    let added = hidden.len();
    hidden.extend(more);
    let mut placed = Placed {
        has_lock_word: has_lock_word || !has_none,
        has_finalizer_link: above.has_finalizer_link || finalizes,
        ..Placed::default()
    };
    let count = |of: &[Fits], f: Fits| of.iter().filter(|o| **o == f).count() as u32;
    let both = |f: Fits| count(own, f) + count(&hidden, f);
    let bytes = |of: &[Fits]| of.iter().map(|f| if *f == Fits::Double { 8 } else { 4 }).sum::<u32>();
    if let Some(line) = line {
        let first = (start + bytes(&hidden)) / 8 * 8 + line;
        let mut next = [first, first + 8 * count(own, Fits::Double), 0];
        next[2] = next[1] + 4 * count(own, Fits::Reference);
        placed.at = takes(own, &mut next, &mut None);
        let mut next = [start, start + 8 * count(&hidden, Fits::Double), 0];
        next[2] = next[1] + 4 * count(&hidden, Fits::Reference);
        placed.hidden = takes(&hidden, &mut next, &mut None).split_off(added);
        placed.size = (first + bytes(own)).next_multiple_of(line);
        return placed;
    }
    let (mut first, mut end) = (start, start + bytes(own) + bytes(&hidden));
    if start % 8 != 0 && both(Fits::Double) > 0 {
        free = start;
        (first, end) = (first + 4, end + 4);
    }
    // Who has the free place: one of the class's own that isn't a reference, or one of these, or the same of the JVM's.
    let mut fills = None;
    if free > 0 && both(Fits::Single) + both(Fits::Reference) > 0 {
        let (is_own, kind) = match () {
            _ if count(own, Fits::Single) > 0 => (true, Fits::Single),
            _ if count(own, Fits::Reference) > 0 => (true, Fits::Reference),
            _ if count(&hidden, Fits::Single) > 0 => (false, Fits::Single),
            _ => (false, Fits::Reference),
        };
        fills = Some((is_own, kind, std::mem::take(&mut free)));
        end -= 4;
    }
    let has_place = |is_own: bool, f: Fits| fills.is_some_and(|(o, k, _)| (o, k) == (is_own, f)) as u32;
    let references = first + 8 * both(Fits::Double);
    let singles =
        references + 4 * (both(Fits::Reference) - has_place(true, Fits::Reference) - has_place(false, Fits::Reference));
    let mut next = [first, references, singles];
    let of = |is: bool| fills.filter(|(o, ..)| *o == is).map(|(_, k, at)| (k, at));
    placed.at = takes(own, &mut next, &mut of(true));
    // All of a class's own of a kind are before the first of the JVM's.
    placed.hidden = takes(&hidden, &mut next, &mut of(false)).split_off(added);
    placed.size = end.next_multiple_of(8);
    placed.free = if end % 8 != 0 { end } else { free };
    placed
}

/// Gives each its place, the next for its kind; the first of a kind the one that was left free for it.
fn takes(fields: &[Fits], next: &mut [u32; 3], free: &mut Option<(Fits, u32)>) -> Vec<u32> {
    let mut at = vec![];
    for f in fields {
        if let Some((_, place)) = free.take_if(|(k, _)| k == f) {
            at.push(place);
            continue;
        }
        let next = &mut next[*f as usize];
        at.push(*next);
        *next += if *f == Fits::Double { 8 } else { 4 };
    }
    at
}
