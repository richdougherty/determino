//! A JVM's objects: how they are made, where their parts are, and what there is at an address.

use crate::guest::{stop, Bytes, Request, Stop, NATIVE_MEMORY_ERROR};
use crate::jvm::intrinsics::{Intrinsic, Way};
use crate::jvm::layout::{Width, OUTSIDE};
use crate::jvm::link::class_in;
use crate::jvm::loaders::{shown, told};
use crate::jvm::native_memory::SUSPECT;
use crate::jvm::*;
use crate::memory::{Memory, Order};
use crate::pieces::PIECE;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Which of all the objects that a run has made: the first is 0, and no two have the same. It says which
/// object one is for as long as the run goes on, also after it has gone: what is kept about an object outside the heap
/// is kept by this.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Debug, Default, Serialize, Deserialize)]
#[serde(transparent)]
pub struct Serial(pub u64);

impl std::fmt::Display for Serial {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        self.0.fmt(f)
    }
}

/// Where an object is in the list of those that are there, from 0. It rises with the [`Serial`], so the list is in the
/// order in which the objects were made. Not to be kept beyond a collection.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Debug)]
pub struct Number(pub u32);

impl Number {
    pub fn index(self) -> usize {
        self.0 as usize
    }
}

/// Which objects have which numbers, since a collection moved those that stayed to the front of the list.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Numbering {
    /// From a number on, which object each is: one's number and its serial, and those after it count on from both. In
    /// the order of both. Empty: every object has the number that its serial says.
    pub(crate) runs: Vec<(u32, u64)>,
    /// A collection packs the list when it is longer than twice what stays and this.
    pub floor: u32,
    /// With more than so many in the list, the run stops.
    pub most: u32,
}

/// So long a list isn't worth packing.
const FLOOR: u32 = 1 << 16;
const MOST: u32 = u32::MAX - 1024;

impl Default for Numbering {
    fn default() -> Numbering {
        Numbering { runs: vec![], floor: FLOOR, most: MOST }
    }
}

impl Numbering {
    pub(crate) fn is_plain(&self) -> bool {
        *self == Numbering::default()
    }

    /// Whether a collection has moved objects in the list.
    pub fn is_packed(&self) -> bool {
        !self.runs.is_empty()
    }

    /// The run that a number is in, and the first number of the next.
    fn run_of(&self, n: u32) -> ((u32, u64), Option<u32>) {
        let after = self.runs.partition_point(|r| r.0 <= n);
        (after.checked_sub(1).map_or((0, 0), |i| self.runs[i]), self.runs.get(after).map(|r| r.0))
    }

    pub(crate) fn serial_of(&self, n: Number) -> Serial {
        let ((number, serial), _) = self.run_of(n.0);
        Serial(serial + (n.0 - number) as u64)
    }

    /// The number of this object or, if a collection took it out of the list, of the next one that it left.
    fn from(&self, object: Serial) -> u64 {
        let after = self.runs.partition_point(|r| r.1 <= object.0);
        let (number, serial) = after.checked_sub(1).map_or((0, 0), |i| self.runs[i]);
        let n = number as u64 + (object.0 - serial);
        self.runs.get(after).map_or(n, |next| n.min(next.0 as u64))
    }

    fn number_of(&self, object: Serial) -> Option<Number> {
        let n = u32::try_from(self.from(object)).ok().map(Number)?;
        (self.serial_of(n) == object).then_some(n)
    }

    /// The object of a serial has this number from now on, and those that are made next count on.
    pub(crate) fn has(&mut self, n: u32, object: Serial) {
        let expected = self.runs.last().map_or(n as u64, |r| r.1 + (n - r.0) as u64);
        if expected != object.0 {
            self.runs.push((n, object.0));
        }
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Object {
    pub at: u64,
    pub class: u32,
    /// How many times eight bytes it is, with its header.
    pub words: u32,
    pub kind: Kind,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Kind {
    Instance,
    Array(u32),
    /// What a lambda captured, in slots. Simple: never changes, and seen by all at once.
    Lambda(Vec<i64>),
    /// The Class object of this class.
    Mirror(u32),
    Statics,
    /// Eight bytes outside every object.
    Raw,
    /// Memory outside the heap, so many bytes.
    Bytes(u32),
}

/// What is at an address, and how a program reads it.
pub struct Typed {
    pub name: String,
    pub at: u64,
    /// The object whose it is, by which a thread finds it. 0: it is a static field.
    pub base: i64,
    pub each: Element,
    pub descriptor: String,
    pub is_volatile: bool,
    pub is_final: bool,
}

/// Which word of memory it is in, for [`Jvm::owners`]. An address has more bits than an index where determino itself runs with 32.
#[inline]
pub fn word_of(at: i64) -> usize {
    usize::try_from(at as u64 / 8).unwrap_or(usize::MAX)
}

/// So many bytes at the end are for what isn't in the heap, and for what the JVM makes without looking for room.
const RESERVED_FOR_OTHERS: u64 = 1 << 30;

/// Where new objects go. As long as there are addresses that no object had yet, each has one of these: so an address says which object
/// it is, also of one that has gone. Only then those that collections gave back are used again, in whole pages.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Addresses {
    /// If objects are to be below some address: a test needn't make as many as there is usually room for.
    pub below: Option<u64>,
    /// Whether addresses are used again by now.
    pub are_used_again: bool,
    /// How often a collection found such.
    pub times: u64,
    /// These are, in words from the one to the other: the last first.
    free: Vec<(usize, usize)>,
}

impl Addresses {
    /// Which of them fits so many words. One that a small object doesn't fit in any more is nearly used up.
    fn fit(&self, words: usize) -> Option<usize> {
        let fits = |(from, to): &(usize, usize)| to - from >= words;
        let last = if words <= PIECE { 2 } else { self.free.len() };
        self.free.iter().rev().take(last).position(fits).map(|n| self.free.len() - 1 - n)
    }

    fn has(&self, words: usize) -> bool {
        self.fit(words).is_some()
    }

    #[inline]
    fn takes(&mut self, words: usize) -> Option<usize> {
        // As long as there are others.
        if self.free.is_empty() {
            return None;
        }
        self.takes_again(words)
    }

    fn takes_again(&mut self, words: usize) -> Option<usize> {
        let n = self.fit(words)?;
        if words <= PIECE {
            self.free.truncate(n + 1);
        }
        let from = self.free[n].0;
        self.free[n].0 += words;
        if self.free[n].0 == self.free[n].1 {
            self.free.remove(n);
        }
        Some(from)
    }

    /// Of these pages, which are the only ones from now on: the lowest are used first.
    pub(super) fn are_free(&mut self, pages: impl DoubleEndedIterator<Item = (usize, usize)>) {
        self.free = pages.rev().collect();
        self.times += 1;
    }
}

impl Jvm {
    /// So many bytes with its header, rounded up to a multiple of eight.
    pub(crate) fn make(&mut self, class: u32, size: u64, kind: Kind) -> i64 {
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let is_small = is_openj9 && kind.is_in_heap();
        let size = if is_small { size.max(layout_openj9::SMALLEST as u64) } else { size };
        self.used += if kind.is_in_heap() { 8 * size.div_ceil(8) } else { 0 };
        self.most_used = self.most_used.max(self.used);
        self.collected.most_new = self.collected.most_new.max(self.used.saturating_sub(self.collected.old));
        let words = size.div_ceil(8);
        let from = self.new_place(words as usize);
        let at = 8 * from as u64;
        if kind != Kind::Statics {
            if self.made_of.len() <= class as usize {
                self.made_of.resize(class as usize + 1, (0, 0));
            }
            let made = &mut self.made_of[class as usize];
            *made = (made.0 + 1, made.1 + 8 * words);
        }
        self.objects.push(Object { at, class, words: words as u32, kind });
        self.owners.set(from, from + words as usize, self.objects.len() as u32);
        at as i64
    }

    /// Takes so many words: of what is to be used again if there is such, or else after all others.
    fn new_place(&mut self, words: usize) -> usize {
        self.addresses.takes(words).unwrap_or_else(|| {
            let from = self.owners.len();
            self.owners.extend(words, 0);
            from
        })
    }

    pub(crate) fn make_array(&mut self, class: u32, count: u32) -> i64 {
        let size = self.size_of_array(class, count);
        self.make(class, size, Kind::Array(count))
    }

    /// Which the next object will be.
    pub fn next_serial(&self) -> Serial {
        self.numbering.serial_of(Number(self.objects.len() as u32))
    }

    /// The class of the object there, if OpenJ9 has a word for its monitor in it: arrays have none, and few others.
    pub fn class_with_a_lock_word(&self, at: u64) -> Option<u32> {
        let o = self.object(at as i64).ok().filter(|o| o.at == at)?;
        let is = matches!(o.kind, Kind::Instance | Kind::Lambda(_) | Kind::Mirror(_));
        (is && self.classes[o.class as usize].has_lock_word).then_some(o.class)
    }

    /// Whether it is the JDK's class of one of these names.
    pub fn is_one_of_the_boot_loaders(&self, class: u32, names: &[&str]) -> bool {
        let c = &self.classes[class as usize];
        names.contains(&&*c.name) && c.file.as_ref().is_some_and(|f| f.loader == 0)
    }

    /// As `Instrumentation` tells it, or the heap's own count.
    pub(crate) fn size_of(&self, reference: i64) -> Result<u64, Trouble> {
        let o = self.object(reference)?;
        let size = match o.kind {
            Kind::Array(count) => self.size_of_array(o.class, count),
            _ => self.classes[o.class as usize].size as u64,
        };
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let size = if is_openj9 { size.max(layout_openj9::SMALLEST as u64) } else { size };
        Ok(size.next_multiple_of(8))
    }

    pub(crate) fn size_of_array(&self, class: u32, count: u32) -> u64 {
        let each = self.classes[class as usize].each;
        let size = self.first(each) + count as u64 * each.size() as u64;
        if self.keeps_where_elements_are() {
            size.max(24)
        } else {
            size
        }
    }

    /// What is before an object's fields.
    pub fn header(&self) -> u32 {
        match self.flavour {
            Flavour::HotSpot | Flavour::Art => self.own_width().header(),
            Flavour::OpenJ9 => layout_openj9::HEADER,
        }
    }

    /// How far into an array its elements begin.
    pub fn first(&self, each: Element) -> u64 {
        match self.flavour {
            Flavour::OpenJ9 => {
                // The class pointer, and how many they are; and with some policy where they are.
                return layout_openj9::HEADER as u64 + if self.keeps_where_elements_are() { 12 } else { 4 };
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        self.own_width().before(each.size()) as u64
    }

    /// Compact headers are as long as those of 32 bits.
    fn own_width(&self) -> Width {
        if self.choices.compact_headers || self.flavour == Flavour::Art {
            Width::Bits32
        } else {
            self.width
        }
    }

    /// The offset by which Unsafe knows the first element.
    pub(crate) fn offset_of_first(&self, each: Element) -> u64 {
        if self.keeps_where_elements_are() {
            0
        } else {
            self.first(each)
        }
    }

    /// With this policy an array of OpenJ9's says where its elements are, and Unsafe counts from there.
    fn keeps_where_elements_are(&self) -> bool {
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        is_openj9 && self.chosen_collector.as_deref() == Some("balanced")
    }

    /// Where the elements of an array of bytes begin.
    pub fn bytes_of(&self, array: i64) -> u64 {
        array as u64 + self.first(Element::Byte)
    }

    /// Whether there is room for so many bytes in the heap, and addresses for them.
    pub(crate) fn room(&self, size: u64) -> Result<(), Trouble> {
        if self.objects.len() >= self.numbering.most as usize {
            return stop("more objects at once than their numbers can tell apart")?;
        }
        if !self.fits(size) || !self.has_addresses(size) {
            return Err(Trouble::Room(size));
        }
        Ok(())
    }

    /// No object is from there on: references have no bits for it, or mapped files are there.
    fn end_of_addresses(&self) -> u64 {
        let end = match self.width {
            Width::Bits32 => self.width.files(),
            Width::Bits64 => (1 << 32) << crate::memory::REFERENCE_SHIFT,
        };
        self.addresses.below.map_or(end, |below| below.min(end))
    }

    /// Whether there are addresses for a new object of so many bytes. If not, a collection finds some that can be used again.
    pub fn has_addresses(&self, size: u64) -> bool {
        let (end, taken) = (self.end_of_addresses(), 8 * self.owners.len() as u64);
        // One too large for any heap isn't a matter of addresses.
        let Some(needs) = size.checked_add(taken + RESERVED_FOR_OTHERS.min(end / 32)) else { return true };
        needs <= end || self.addresses.has(size.div_ceil(8) as usize)
    }

    /// The same for what isn't in the heap: no collection goes before it.
    pub(super) fn addresses_outside(&self, size: u64) -> Result<(), Trouble> {
        let is_there = self.addresses.has(size.div_ceil(8) as usize + 2);
        if !is_there && size.saturating_add(8 * self.owners.len() as u64 + 64) > self.end_of_addresses() {
            return stop(self.no_addresses(size))?;
        }
        Ok(())
    }

    pub fn no_addresses(&self, size: u64) -> String {
        let end = self.end_of_addresses() >> 20;
        format!("no {size} bytes in a row are left of the {end} MB that objects and native memory can have together")
    }

    pub(super) fn room_for_array(&self, class: u32, count: i64) -> Result<(), Trouble> {
        // The most that HotSpot's sizes allow; it doesn't look for room then. OpenJ9 says no more of it than of a full heap.
        // Android's knows no such limit, only that of its heap.
        if count > i32::MAX as i64 - 2 && self.flavour != Flavour::Art {
            return Err(Trouble::Exhausted(match self.flavour {
                Flavour::HotSpot | Flavour::Art => crate::jvm::limits::ARRAY,
                Flavour::OpenJ9 => crate::jvm::limits::HEAP,
            }));
        }
        self.room(self.size_of_array(class, count as u32))
    }

    #[inline]
    pub fn object(&self, reference: i64) -> Result<&Object, Trouble> {
        // The number of nobody is none of the list, either.
        let n = self.owners.get(word_of(reference)) as usize;
        match self.objects.get(n.wrapping_sub(1)) {
            Some(o) => Ok(o),
            None => self.no_object(reference),
        }
    }

    /// Whether there is an object. Quicker than to ask for it, and most accesses to a field need no more.
    #[inline]
    pub(crate) fn is_there(&self, reference: i64) -> bool {
        self.owners.get(word_of(reference)) != 0
    }

    /// Where something so far into an object is.
    #[inline]
    pub(crate) fn within(&self, reference: i64, offset: u32) -> Result<u64, Trouble> {
        if !self.is_there(reference) {
            self.no_object(reference)?;
        }
        Ok(reference as u64 + offset as u64)
    }

    #[cold]
    fn no_object(&self, reference: i64) -> Result<&Object, Trouble> {
        if self.was_collected(reference) {
            return stop(format!("the object at {reference}, which was collected, is still used"))?;
        }
        null()
    }

    /// Which object has this word: they count up as objects are made. None for a word that is no object's.
    pub fn serial(&self, reference: i64) -> Option<Serial> {
        self.number(reference).map(|n| self.serial_of(n))
    }

    /// Where the object that has this word is in the list.
    pub(crate) fn number(&self, reference: i64) -> Option<Number> {
        self.owners.get(word_of(reference)).checked_sub(1).map(Number)
    }

    /// Which object the one at this place of the list is.
    pub(crate) fn serial_of(&self, n: Number) -> Serial {
        self.numbering.serial_of(n)
    }

    /// How long the list of objects is, with the places of those that have gone since it was packed.
    pub fn places(&self) -> usize {
        self.objects.len()
    }

    /// The objects that are there, in the order in which they were made.
    pub fn all_objects(&self) -> impl Iterator<Item = &Object> {
        self.objects.iter()
    }

    /// Those that were made from one on and before another, as far as they are still there.
    pub fn made_between(&self, from: Serial, before: Serial) -> impl Iterator<Item = &Object> {
        let place = |s: Serial| usize::try_from(self.numbering.from(s)).unwrap_or(usize::MAX);
        self.objects.range(place(from), place(before)).map(|(_, o)| o)
    }

    /// Those that were made from one on, as far as they are still there.
    pub fn made_since(&self, from: Serial) -> impl Iterator<Item = &Object> {
        self.made_between(from, self.next_serial())
    }

    /// Where in the list an object is, if it is there.
    pub fn number_by_serial(&self, object: Serial) -> Option<Number> {
        self.numbering.number_of(object).filter(|n| self.objects.get(n.index()).is_some())
    }

    /// Where the object is in memory.
    pub fn by_serial(&self, object: Serial) -> Option<u64> {
        self.objects.get(self.number_by_serial(object)?.index()).map(|o| o.at)
    }

    /// Whether this access that the instruction asks for is two: a plain one of 8 bytes on a machine of 32 bits. Simple:
    /// also where HotSpot has one instruction for it, as for a double and in the x86 interpreter for a field. All that
    /// one can give two give too, when nobody comes between them.
    #[inline]
    pub(super) fn halves(&self, ins: Ins, r: &Request) -> bool {
        self.width == Width::Bits32 && Jvm::is_two(ins, r)
    }

    fn is_two(ins: Ins, r: &Request) -> bool {
        let whole = matches!(ins, Ins::GetAt(Element::Whole, _) | Ins::PutAt(Element::Whole, _));
        let plain = matches!(
            r,
            Request::Load { size: 8, order: Order::Plain, .. } | Request::Store { size: 8, order: Order::Plain, .. }
        );
        plain && !whole
    }

    /// An object's hash if its class has none of its own: 31 bits, or 25 in the shorter mark of a JVM with 32, and never
    /// 0 but for null, as HotSpot's.
    pub(super) fn identity(&self, reference: i64) -> i64 {
        // Counted from 1, as before there were serials: 0 is null's.
        match self.serial(reference).map_or(0, |s| s.0 + 1) {
            0 => 0,
            n if self.salt == 0 => match self.width {
                Width::Bits32 => spread(n, 25),
                _ if self.flavour.hashes_can_be_below_zero => spread(n, 32) as i32 as i64,
                _ => spread(n, 31),
            },
            n if self.width == Width::Bits32 => (self.mixed(n) as i64 & 0x1ff_ffff).max(1),
            n if self.flavour.hashes_can_be_below_zero => match self.mixed(n) as i32 as i64 {
                0 => 1,
                h => h,
            },
            n => (self.mixed(n) as i64 & 0x7fff_ffff).max(1),
        }
    }

    pub fn class_of(&self, reference: i64) -> Result<&Class, Trouble> {
        Ok(&self.classes[self.object(reference)?.class as usize])
    }

    /// The next word of what this object keeps. After the last it keeps nothing.
    pub(super) fn next_told(&mut self, key: i64) -> i64 {
        let Some(words) = self.reports.get_mut(&key) else { return 0 };
        let v = words.pop_front().unwrap_or(0);
        if words.is_empty() {
            self.reports.remove(&key);
        }
        v
    }

    pub(crate) fn mirrored(&self, reference: i64) -> Result<u32, Trouble> {
        match self.object(reference)?.kind {
            Kind::Mirror(c) => Ok(c),
            _ => Err(Stop("something else as a Class".into()).into()),
        }
    }

    /// The value that an address is in: its name, where it begins, and what it is; nothing for the object itself.
    fn part(&self, a: u64) -> Option<(String, u64, Option<Element>)> {
        let o = self.object(a as i64).ok()?;
        let (c, from) = (&self.classes[o.class as usize], a - o.at);
        let name = told(&c.name);
        let own = match &o.kind {
            Kind::Statics => format!("{name}'s initialization"),
            Kind::Mirror(k) => format!("{}.class", told(&self.classes[*k as usize].name)),
            Kind::Bytes(_) => format!("memory@{}", o.at + OUTSIDE as u64),
            // Whoever asks for a name at each step asks for few objects themselves: only they are looked for.
            _ => match (from < self.header() as u64)
                .then(|| self.interned.iter().find(|t| *t.1 == o.at as i64))
                .flatten()
            {
                Some((text, _)) => format!("{text:?}"),
                None => format!("{name}@{}", o.at),
            },
        };
        let element = |e: Element, first: u64| {
            let i = from.checked_sub(first)? / e.size() as u64;
            Some((format!("{own}[{i}]"), o.at + first + i * e.size() as u64, Some(e)))
        };
        let field = |all: &[Field], on: &str| {
            let of = |f: &&Field| (f.at as u64..f.at as u64 + Element::of(&f.descriptor).size() as u64).contains(&from);
            let f = all.iter().find(of)?;
            Some((format!("{on}.{}", f.name), o.at + f.at as u64, Some(Element::of(&f.descriptor))))
        };
        let found = match &o.kind {
            Kind::Statics => field(&c.statics, &name),
            Kind::Raw => Some(("the next thread's id".into(), o.at + OUTSIDE as u64, Some(Element::Wide))),
            Kind::Bytes(_) => element(Element::Byte, OUTSIDE as u64),
            // What is after the last element is padding.
            Kind::Array(n) => {
                let first = self.first(c.each);
                element(c.each, first).filter(|_| from < first + *n as u64 * c.each.size() as u64)
            }
            _ => field(&c.fields, &format!("{name}@{}", o.at)),
        };
        found.or(Some((own, o.at, None)))
    }

    /// The field or the element that an address is in.
    pub fn typed(&self, a: u64) -> Option<Typed> {
        let (name, at, each) = self.part(a)?;
        let each = each?;
        let o = self.object(a as i64).ok()?;
        let c = &self.classes[o.class as usize];
        let is_static = o.kind == Kind::Statics;
        let fields = if is_static { &c.statics } else { &c.fields };
        let field = match o.kind {
            Kind::Array(_) | Kind::Bytes(_) | Kind::Raw => None,
            _ => fields.iter().find(|f| o.at + f.at as u64 == at),
        };
        let descriptor = field.map(|f| &*f.descriptor).or(c.element.as_deref()).unwrap_or("").to_string();
        let is_volatile = field.is_some_and(|f| f.flags & crate::jvm::link::VOLATILE != 0);
        let is_final = field.is_some_and(|f| f.flags & crate::jvm::link::FINAL != 0);
        Some(Typed { name, at, base: if is_static { 0 } else { o.at as i64 }, each, descriptor, is_volatile, is_final })
    }

    /// The value that memory has or gets there as these bits: of a reference the address. Another is as it was given.
    pub fn value_of(&self, a: u64, bits: i64) -> i64 {
        match self.part(a) {
            Some((_, _, Some(e @ Element::Reference))) => e.loaded(bits),
            _ => bits,
        }
    }

    /// Whether what is at an address belongs to the JDK as far as can be told: a field of one of its classes, or an element of an array
    /// of those or of bytes, which is what Strings are made of. Arrays of other numbers may be anybody's.
    pub fn is_the_jdks(&self, a: u64) -> bool {
        let Ok(o) = self.object(a as i64) else { return true };
        match self.classes[o.class as usize].element.as_deref() {
            Some(e) if e.len() == 1 => e == "B",
            _ => self.is_jdks(o.class),
        }
    }

    /// The String that stands for these words in the program, if it has come to be.
    pub fn interned_text(&self, words: &str) -> Option<i64> {
        self.interned.get(words).copied()
    }

    /// Where a field of an object is, or an element of an array by its number.
    pub fn address_in(&self, object: i64, part: &str) -> Option<u64> {
        let o = self.object(object).ok()?;
        let c = &self.classes[o.class as usize];
        match o.kind {
            Kind::Array(n) => {
                let i = part.parse::<u64>().ok().filter(|i| *i < n as u64)?;
                Some(o.at + self.first(c.each) + i * c.each.size() as u64)
            }
            _ => c.fields.iter().rev().find(|f| f.name == part).map(|f| o.at + f.at as u64),
        }
    }

    /// A name for an address: a static field, a field, an element, or the object itself.
    pub fn place(&self, a: u64) -> Option<String> {
        if a == crate::jvm::collect::LIST {
            return Some("the JVM's list of cleared references".into());
        }
        if self.system.is_mac() && a == crate::jvm::collect::TIME {
            return Some("the JVM's last time".into());
        }
        if self.flavour == Flavour::Art && a == crate::jvm::collect::ASKED {
            return Some("what the heap's own thread is asked for".into());
        }
        if a == crate::jvm::collect::TOLD {
            return Some("the JVM's list of virtual threads to tell".into());
        }
        let (name, at, _) = self.part(a)?;
        Some(if a == at { name } else { format!("{name}+{}", a - at) })
    }

    /// The classes above that of the object that an address is in, the nearest first.
    pub fn above(&self, a: u64) -> impl Iterator<Item = String> + '_ {
        let of = |c: u32| self.classes[c as usize].above;
        let first = self.object(a as i64).ok().and_then(|o| of(o.class));
        std::iter::successors(first, move |c| of(*c)).map(|c| told(&self.classes[c as usize].name))
    }

    /// The value that a byte is in: its name, where it begins, how long it is, and itself.
    pub fn value(&self, a: u64, memory: &Memory) -> Option<(String, u64, u8, i64)> {
        let (name, at, e) = self.part(a)?;
        let Some(e) = e else { return Some((self.place(a)?, a, 1, memory.at(a, 1))) };
        Some((name, at, e.size(), e.loaded(memory.at(at, e.size()))))
    }

    /// The bytes of its objects now, the most that it was, and the limit (0: none was set).
    pub fn heap_use(&self) -> (u64, u64, u64) {
        (self.used, self.most_used, self.heap)
    }

    /// Of each class: how many objects were made, and their bytes in the heap. What was collected counts too.
    pub fn allocated(&self) -> BTreeMap<String, (u64, u64)> {
        let named = self.classes.iter().zip(self.made_of.iter()).filter(|(_, n)| n.0 > 0);
        named.map(|(c, n)| (told(&c.name), *n)).collect()
    }

    pub fn length(&self, array: i64) -> Result<i64, Trouble> {
        match self.object(array)?.kind {
            Kind::Array(n) => Ok(n as i64),
            _ => Err(Stop("something else as an array".into()).into()),
        }
    }

    /// Whether this can be an element of the array.
    pub(crate) fn takes(&self, array: i64, v: i64) -> Result<bool, Trouble> {
        let of = self.class_of(array)?.element.as_deref().filter(|e| v != 0 && e.len() > 1);
        let of = of.and_then(|of| self.class_names.get(class_in(of)));
        Ok(of.is_none_or(|of| self.is_a(self.object(v).map_or(*of, |o| o.class), *of)))
    }

    /// HotSpot's words when an array takes one element of another, and not the next.
    pub(super) fn no_copy(&self, from: i64, to: i64) -> Result<String, Trouble> {
        let of = |a| self.class_of(a).map(|c| class_in(c.element.as_deref().unwrap_or("")));
        let (from, to) = (of(from)?, of(to)?);
        let (a, b) = (shown(from), shown(to));
        let is_above = |(a, b): (&u32, &u32)| self.is_a(*b, *a);
        Ok(match self.class_names.get(from).zip(self.class_names.get(to)).is_some_and(is_above) {
            true => format!(
                "arraycopy: element type mismatch: can not cast one of the elements of {a}[] to the type of the \
                 destination array, {b}"
            ),
            false => format!("arraycopy: type mismatch: can not copy {a}[] into {b}[]"),
        })
    }

    pub(super) fn element(&self, array: i64, i: i64, e: Element) -> Result<u64, Trouble> {
        match self.object(array)?.kind {
            // A string's bytes, two for a character: there are half as many.
            Kind::Array(n)
                if e == Element::Char && 2 * i + 1 >= n as i64 && self.class_of(array)?.each == Element::Byte =>
            {
                Err(self.flavour.no_index(2 * i, n))
            }
            Kind::Array(n) if i >= 0 && i < n as i64 => Ok(array as u64 + self.first(e) + i as u64 * e.size() as u64),
            Kind::Array(n) => Err(self.flavour.no_index(i, n)),
            _ => Err(Stop("something else as an array".into()).into()),
        }
    }

    /// What an array's elements are, if the instruction doesn't say.
    pub(super) fn each(&self, array: i64, e: Element) -> Result<Element, Trouble> {
        Ok(if e == Element::Any { self.class_of(array)?.each } else { e })
    }

    /// The same for the field at an offset.
    pub(super) fn field_at(&self, object: i64, offset: i64, e: Element) -> Result<Element, Trouble> {
        if e != Element::Any {
            return Ok(e);
        }
        let found = self.class_of(object)?.fields.iter().find(|f| f.at as i64 == offset);
        Ok(found.map(|f| Element::of(&f.descriptor)).ok_or_else(|| Stop(format!("no field at {offset}")))?)
    }

    /// The bytes that a copy takes all at once, if it does and has any.
    pub(super) fn copies_at_once(&self, [from, at, to, to_at, n]: [i64; 5]) -> Result<Option<Bytes>, Trouble> {
        if self.way_of(Intrinsic::ArrayCopy) != Way::Whole
            || n <= 0
            || self.copy_checks(from, at, to, to_at, n).is_err()
        {
            return Ok(None);
        }
        let each = self.each(from, Element::Any)?;
        if each == Element::Reference {
            return Ok(None);
        }
        // One element after the other if there are more than that.
        let Some(count) = (n as u32).checked_mul(each.size() as u32) else { return Ok(None) };
        Ok(Some(Bytes::At { from: self.element(from, at, each)?, count }))
    }

    /// HotSpot's checks before a copy, with its words.
    pub(super) fn copy_checks(&self, from: i64, at: i64, to: i64, to_at: i64, n: i64) -> Result<(), Trouble> {
        if self.flavour == Flavour::Art {
            return self.android_copy_checks(from, at, to, to_at, n);
        }
        let (a, b) = (self.class_of(from)?, self.class_of(to)?);
        let no_store = |what: String| Err(self.flavour.no_store(format!("arraycopy: {what}")));
        let no_index = |at, size, what: String| Err(self.flavour.no_copy(format!("arraycopy: {what}"), at, size));
        // Objects of any class are "object array" to it.
        let kind = |c: &Class| {
            let one = c.element.as_ref().filter(|e| e.len() == 1);
            one.map(|e| Jvm::primitive_name(e).to_string())
        };
        for (c, what) in [(a, "source"), (b, "destination")] {
            if c.element.is_none() {
                return no_store(format!("{what} type {} is not an array", shown(&c.name)));
            }
        }
        let name = |c: &Class| kind(c).unwrap_or("object array".into());
        if kind(a) != kind(b) {
            return no_store(format!("type mismatch: can not copy {}[] into {}[]", name(a), name(b)));
        }
        let size = |r: i64| match self.object(r).map(|o| &o.kind) {
            Ok(Kind::Array(n)) => *n as i64,
            _ => 0,
        };
        for (at, c, size, what) in [(at, a, size(from), "source"), (to_at, b, size(to), "destination")] {
            if at < 0 {
                return no_index(at, size, format!("{what} index {at} out of bounds for {}[{size}]", name(c)));
            }
        }
        if n < 0 {
            return no_index(n, 0, format!("length {n} is negative"));
        }
        for (at, c, size, what) in [(at, a, size(from), "source"), (to_at, b, size(to), "destination")] {
            if at + n > size {
                return no_index(
                    at,
                    size,
                    format!("last {what} index {} out of bounds for {}[{size}]", at + n, name(c)),
                );
            }
        }
        Ok(())
    }

    /// Where these bytes begin: all of them in one array, from its element of that number, or with null at an address
    /// outside the heap.
    pub(crate) fn bytes_at(&self, array: i64, at: i64, count: i64) -> Result<u64, Trouble> {
        if array != 0 {
            return match self.object(array)?.kind {
                Kind::Array(n) if at >= 0 && count >= 0 && at + count <= n as i64 => {
                    Ok(self.bytes_of(array) + at as u64)
                }
                _ => Err(Trouble::Throw("java/lang/IndexOutOfBoundsException", None)),
            };
        }
        match self.at_offset(0, at, count)? {
            // The machine looks at what a call of the system reads and writes.
            found if found & SUSPECT == 0 || self.is_native(found) => Ok(found & !SUSPECT),
            _ => stop(format!("a system call with {count} bytes at {at}, which is no address"))?,
        }
    }

    /// Where these bytes are that Unsafe names: in one object behind its header, or outside the heap. There the address is
    /// marked with [`SUSPECT`] if the machine has to look at it first.
    pub(super) fn at_offset(&self, object: i64, offset: i64, count: i64) -> Result<u64, Trouble> {
        let at = object.wrapping_add(offset);
        if object == 0 {
            return Ok(self.marked(at as u64, count as u64));
        }
        let Ok(o) = self.object(object) else {
            return Err(Stop(format!("Unsafe with {count} bytes at {offset} of {object}")).into());
        };
        if let Some(at) = self.static_by_offset(o, offset, count) {
            return Ok(at);
        }
        let header = self.header();
        let at = match &o.kind {
            Kind::Array(_) => {
                let each = self.classes[o.class as usize].each;
                at + (self.first(each) - self.offset_of_first(each)) as i64
            }
            _ => at,
        };
        let (from, size) = match &o.kind {
            Kind::Array(n) => {
                let each = self.classes[o.class as usize].each;
                (self.first(each), *n as u64 * each.size() as u64)
            }
            Kind::Statics => (header as u64, u64::MAX / 2),
            // Its characters are behind its fields.
            Kind::Instance if self.is_android_text(o.class) => (header as u64, 8 * o.words as u64 - header as u64),
            _ => (header as u64, (self.classes[o.class as usize].size.max(header) - header) as u64),
        };
        if at < 0 || (at as u64) < o.at + from || at as u64 + count as u64 > o.at + from + size {
            let class = told(&self.classes[o.class as usize].name);
            let (named, first) = match &o.kind {
                Kind::Array(n) => {
                    let each = self.classes[o.class as usize].each;
                    (class.replacen("[]", &format!("[{n}]"), 1), self.offset_of_first(each))
                }
                _ => (class, from),
            };
            let its =
                if size == 0 { "which has no".into() } else { format!("offsets {first} to {}", first + size - 1) };
            let its = match &o.kind {
                Kind::Array(_) if size == 0 => format!("{its} elements"),
                Kind::Array(_) => format!("whose elements are at {its}"),
                _ if size == 0 => format!("{its} fields"),
                _ => format!("whose fields are at {its}"),
            };
            let what = format!("access of {count} bytes at offset {offset} in {named}@{object}, {its}");
            return Err(Stop(format!("{NATIVE_MEMORY_ERROR}out of bounds: {what}")).into());
        }
        Ok(at as u64)
    }

    /// Where an access is that isn't at a multiple of its size, what it is of, and the largest parts of it that are.
    pub(super) fn parts_at(
        &self,
        object: i64,
        offset: i64,
        e: Element,
    ) -> Result<Option<(u64, Element, Element)>, Trouble> {
        let is_whole = |e: Element| (object.wrapping_add(offset) as u64).is_multiple_of(e.size() as u64);
        if matches!(e, Element::Any | Element::Reference) || is_whole(e) {
            return Ok(None);
        }
        let at = self.at_offset(object, offset, e.size() as i64)?;
        let each = match at.trailing_zeros() {
            0 => Element::Byte,
            1 => Element::Short,
            _ => Element::Int,
        };
        Ok(Some((at, e, each)))
    }

    /// The same for one access, which has to be at a multiple of its size.
    pub(super) fn one_at(&self, object: i64, offset: i64, e: Element) -> Result<u64, Trouble> {
        let at = self.at_offset(object, offset, e.size() as i64)?;
        match at.is_multiple_of(e.size() as u64) {
            true => Ok(at),
            false => stop(format!("one access of {} bytes at {offset}, which isn't a multiple of that", e.size()))?,
        }
    }
}

/// Another number of so many bits for each, 0 only for 0. The low bits come from all of them: in a loop the numbers of its objects
/// are evenly apart, and a program that waits for a hash that ends in 0000 could wait for ever.
fn spread(n: u64, bits: u32) -> i64 {
    let (all, half) = ((1 << bits) - 1, bits / 2);
    let mut h = n & all;
    for odd in [0x9e37_79b1, 0x85eb_ca77] {
        h = h.wrapping_mul(odd) & all;
        h ^= h >> half;
    }
    h.max(1) as i64
}

#[cfg(test)]
mod tests {
    use super::*;

    /// After a collection left the objects 0, 1, 2, 10, 11 and 50 of a hundred: each has its place, the next one made
    /// is the hundred and first, and one that went has none.
    #[test]
    fn a_packed_list_says_which_object_is_where() {
        let mut all = Numbering::default();
        assert_eq!(
            (all.serial_of(Number(5)), all.number_of(Serial(5)), all.from(Serial(5))),
            (Serial(5), Some(Number(5)), 5)
        );
        for (n, object) in [0, 1, 2, 10, 11, 50, 100].into_iter().enumerate() {
            all.has(n as u32, Serial(object));
        }
        assert_eq!(all.runs, [(3, 10), (5, 50), (6, 100)]);
        let serials: Vec<u64> = (0..8).map(|n| all.serial_of(Number(n)).0).collect();
        assert_eq!(serials, [0, 1, 2, 10, 11, 50, 100, 101]);
        let numbers = [0, 2, 3, 9, 10, 11, 12, 49, 50, 51, 99, 100, 101].map(|s| all.number_of(Serial(s)).map(|n| n.0));
        let expected =
            [Some(0), Some(2), None, None, Some(3), Some(4), None, None, Some(5), None, None, Some(6), Some(7)];
        assert_eq!(numbers, expected);
        // From an object on: from the next that is there.
        assert_eq!([0, 5, 10, 12, 60, 100, 101].map(|s| all.from(Serial(s))), [0, 3, 3, 5, 6, 6, 7]);
    }

    /// One whose first objects went has no object before the first that stayed.
    #[test]
    fn a_packed_list_can_begin_with_a_later_object() {
        let mut all = Numbering::default();
        [(0, 7), (1, 8), (2, 20)].into_iter().for_each(|(n, object)| all.has(n, Serial(object)));
        assert_eq!(all.runs, [(0, 7), (2, 20)]);
        assert_eq!(
            [0, 6, 7, 8, 9, 20].map(|s| all.number_of(Serial(s)).map(|n| n.0)),
            [None, None, Some(0), Some(1), None, Some(2)]
        );
        assert_eq!([0, 7, 9, 21].map(|s| all.from(Serial(s))), [0, 0, 2, 3]);
    }
}
