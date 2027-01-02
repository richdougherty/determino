//! OpenJ9's lock reservation: a monitor can be kept for the one thread that takes it, which then enters and leaves it
//! without a barrier. Another thread that wants it has the first one halted and ends that for good.
//!
//! The state stands in an object's lock word. On x86 the objects of two classes begin as [`Word::Reserved`]. On POWER
//! any object begins as [`Word::Learning`], and becomes reserved when one thread keeps coming back to it; two counters
//! of its class say how later objects begin.
//!
//! The facts are from OpenJ9's sources at 0.63.1. For x86 the effect was also seen on Semeru 21 and 25.
//!
//! Simple: an object that compiled code makes begins as the counters say when it is made. OpenJ9's compiler takes them
//! when it compiles the method.
//!
//! HotSpot up to 17 has the same as an option, `-XX:+UseBiasedLocking`, for objects of every class: see `Has::Biased`.

use crate::jvm::flavour::Flavour;
use crate::jvm::{Jvm, Serial};
use crate::memory::Memory;
use crate::os::{Process, Program};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// The classes of the JDK whose objects can be reserved on x86.
const ON_X86: [&str; 2] = ["java/lang/StringBuffer", "java/util/Random"];

/// So many times one thread has to come back to a monitor that it learns about before that is reserved for it.
const COMES_BACK: u8 = 1;
/// From so many reservations of its objects on, a class's new ones can begin as reserved.
const RESERVED_LEAST: u32 = 10;
/// And there must be more than so many reservations for each that was cancelled.
const RESERVED_RATIO: u32 = 1024;
/// Below so many cancelled ones a class's new objects begin as learning, whatever else.
const CANCELLED_LEAST: u32 = 10;
/// Above that, if there are more than so many reservations for each cancelled one.
const LEARNING_RATIO: u32 = 256;

/// HotSpot: at so many objects of a class that were taken from a thread, all of them are free again for the first that
/// comes, and at the second number none is kept for a thread any more.
const FREES_ALL: u16 = 20;
const ENDS_ALL: u16 = 40;

/// What an object's lock word says besides who holds the monitor.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Word {
    /// An ordinary monitor. It stays one.
    #[default]
    Flat,
    /// This thread took it last, and came back to it so many times. None: nobody took it yet.
    Learning { by: Option<u32>, times: u8 },
    /// Kept for this thread, whether it holds it or not. None: for the first that comes.
    Reserved { by: Option<u32> },
}

/// How often objects of a class became reserved, and how often that, or the learning, was ended by another thread.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Counters {
    reserved: u16,
    cancelled: u16,
    /// From which of the objects on, by number, they begin as something else than those before.
    begins: Vec<(Serial, Word)>,
}

impl Counters {
    fn first(&self) -> Word {
        let (reserved, cancelled) = (self.reserved as u32, self.cancelled as u32);
        if reserved >= RESERVED_LEAST && reserved > cancelled * RESERVED_RATIO {
            Word::Reserved { by: None }
        } else if cancelled < CANCELLED_LEAST || reserved > cancelled * LEARNING_RATIO {
            Word::Learning { by: None, times: 0 }
        } else {
            Word::Flat
        }
    }

    /// What the object of this number began as.
    fn first_of(&self, object: Serial) -> Word {
        let begins = self.begins.iter().rev().find(|(from, _)| *from <= object);
        begins.map_or(Counters::default().first(), |b| b.1)
    }

    /// `next`: which the next object will be.
    fn counts(&mut self, is_reserved: bool, next: Serial) {
        let (own, other) = match is_reserved {
            true => (&mut self.reserved, &mut self.cancelled),
            false => (&mut self.cancelled, &mut self.reserved),
        };
        if *own == u16::MAX {
            (*own, *other) = (*own >> 1, *other >> 1);
        }
        *own += 1;
        let first = self.first();
        if first != self.first_of(next) {
            self.begins.push((next, first));
        }
    }
}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Reservations {
    /// The words of the objects whose monitor somebody asked for, where they aren't as they began.
    words: BTreeMap<u64, Word>,
    /// By class.
    counters: BTreeMap<u32, Counters>,
}

impl Reservations {
    /// How many objects of the class were taken from a thread.
    fn taken(&self, class: u32) -> u16 {
        self.counters.get(&class).map_or(0, |c| c.cancelled)
    }

    pub(super) fn forgets(&mut self, was_collected: impl Fn(u64) -> bool) {
        self.words.retain(|at, _| !was_collected(*at));
    }

    /// Those that are reserved or learnt about, with whom for.
    pub fn all(&self) -> impl Iterator<Item = (u64, Word)> + '_ {
        self.words.iter().map(|(a, w)| (*a, *w)).filter(|(_, w)| *w != Word::Flat)
    }
}

/// Whether OpenJ9 has it for the processor whose memory this is.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum Has {
    /// Objects of some classes, once each.
    SomeClasses,
    /// Every object, by what was learnt.
    Learns,
    /// HotSpot's biased locking on x86: every object but an array, until other threads have taken many of its class.
    ///
    /// Simple: that a class's count begins again if nothing was taken for 25 seconds isn't here.
    Biased,
}

pub(super) fn has(jvm: &Jvm, memory: &Memory) -> Option<Has> {
    let is_not_openj9 = match jvm.flavour {
        Flavour::HotSpot | Flavour::Art => true,
        Flavour::OpenJ9 => false,
    };
    match () {
        _ if jvm.biases_monitors() => Some(Has::Biased),
        _ if is_not_openj9 => None,
        _ if memory.power().is_some() => Some(Has::Learns),
        _ if memory.has_store_buffers() => Some(Has::SomeClasses),
        _ => None,
    }
}

impl Process {
    /// What the lock word of the object there says.
    pub(super) fn lock_word(&self, a: u64) -> Word {
        let Program::Jvm(j) = &self.program else { return Word::Flat };
        let Some(has) = has(j, &self.memory) else { return Word::Flat };
        let own = &self.monitors.reservations;
        if has == Has::Biased && j.class_with_a_lock_word(a).is_some_and(|c| own.taken(c) >= ENDS_ALL) {
            return Word::Flat;
        }
        if let Some(w) = own.words.get(&a) {
            return *w;
        }
        // An array has no such word. Nor has what isn't an object: a mutex of the JVM's own.
        let Some(class) = j.class_with_a_lock_word(a) else { return Word::Flat };
        match has {
            Has::Biased => Word::Reserved { by: None },
            Has::SomeClasses if j.is_one_of_the_boot_loaders(class, &ON_X86) => Word::Reserved { by: None },
            Has::SomeClasses => Word::Flat,
            Has::Learns => own.counters.get(&class).map_or(Counters::default().first(), |c| {
                j.serial(a as i64).map_or(Counters::default().first(), |o| c.first_of(o))
            }),
        }
    }

    fn set_lock_word(&mut self, a: u64, w: Word) {
        self.monitors.reservations.words.insert(a, w);
    }

    /// One more object of its class became reserved, or no longer can be.
    fn counts_in_its_class(&mut self, a: u64, is_reserved: bool) {
        let Program::Jvm(j) = &self.program else { return };
        if has(j, &self.memory) != Some(Has::Learns) {
            return;
        }
        if let Some(class) = j.class_with_a_lock_word(a) {
            let next = j.next_serial();
            self.monitors.reservations.counters.entry(class).or_default().counts(is_reserved, next);
        }
    }

    /// Whether it takes a moment in which every thread stands still if this is taken from the thread that it is kept for.
    fn ends_for_its_class(&self, a: u64) -> bool {
        let Program::Jvm(j) = &self.program else { return false };
        has(j, &self.memory) == Some(Has::Biased)
            && matches!(self.lock_word(a), Word::Reserved { by: Some(_) })
            && j.class_with_a_lock_word(a).is_some_and(|c| {
                let taken = self.monitors.reservations.taken(c) + 1;
                taken == FREES_ALL || taken == ENDS_ALL
            })
    }

    /// HotSpot: it was kept for a thread and no longer is.
    fn is_taken(&mut self, a: u64) {
        let Program::Jvm(j) = &self.program else { return };
        let Some(class) = j.class_with_a_lock_word(a) else { return };
        let own = &mut self.monitors.reservations;
        let counters = own.counters.entry(class).or_default();
        // As `counts` does it: both halved when one is full, so that their ratio stays.
        if counters.cancelled == u16::MAX {
            (counters.cancelled, counters.reserved) = (counters.cancelled >> 1, counters.reserved >> 1);
        }
        counters.cancelled += 1;
        if counters.cancelled == FREES_ALL {
            // But those that are held are still the thread's.
            let locks = &self.monitors.locks;
            own.words.retain(|at, w| {
                *w == Word::Flat || locks.contains_key(at) || j.class_with_a_lock_word(*at) != Some(class)
            });
        }
    }

    /// Whether another has to stand still before the thread can have the monitor, or ends what it is, and doesn't yet.
    pub(super) fn has_to_halt_another(&self, t: u32, a: u64) -> bool {
        if self.ends_for_its_class(a) {
            return self.threads.numbers().any(|o| o != t && !self.memory.at_rest(o));
        }
        self.is_reserved_for_another(t, a).is_some_and(|o| !self.memory.at_rest(o))
    }

    /// The thread enters it now: it is free, or the thread has it already.
    pub(super) fn notes_an_enter(&mut self, t: u32, a: u64) {
        let new = match self.lock_word(a) {
            Word::Flat => return,
            Word::Learning { by: None, .. } => Word::Learning { by: Some(t), times: 0 },
            Word::Learning { by: Some(by), times } if by == t && times < COMES_BACK => {
                Word::Learning { by: Some(t), times: times + 1 }
            }
            Word::Learning { by: Some(by), .. } if by == t => Word::Reserved { by: Some(t) },
            Word::Reserved { by: None } => Word::Reserved { by: Some(t) },
            Word::Reserved { by: Some(by) } if by == t => return,
            Word::Learning { .. } | Word::Reserved { .. } => return self.is_cancelled(a),
        };
        if new == (Word::Reserved { by: Some(t) }) {
            self.counts_in_its_class(a, true);
        }
        self.set_lock_word(a, new);
    }

    /// Another thread wants it: from now on it is an ordinary one. Who had it reserved is halted for that, with all done that
    /// it did before: see [`Process::is_reserved_for_another`]. If that one holds it, it still does.
    pub(super) fn is_cancelled(&mut self, a: u64) {
        match self.lock_word(a) {
            Word::Flat => return,
            Word::Reserved { by: Some(_) } if self.is_biased() => self.is_taken(a),
            Word::Reserved { by: Some(by) } => {
                let is_free = !self.monitors.locks.contains_key(&a);
                self.memory.hands_over(by, a, is_free);
            }
            Word::Learning { .. } | Word::Reserved { .. } => {}
        }
        self.counts_in_its_class(a, false);
        self.set_lock_word(a, Word::Flat);
    }

    /// A thread waits on it: the JVM makes more of it than a word in its object, and when that goes again the word is an
    /// ordinary one.
    pub(super) fn is_inflated(&mut self, a: u64) {
        if self.is_biased() {
            self.is_cancelled(a);
        } else if self.lock_word(a) != Word::Flat {
            self.set_lock_word(a, Word::Flat);
        }
    }

    /// Whether monitors are kept by HotSpot's rules.
    pub(super) fn is_biased(&self) -> bool {
        matches!(&self.program, Program::Jvm(j) if has(j, &self.memory) == Some(Has::Biased))
    }

    /// It is kept for a thread of the system. A virtual thread that has one and goes on at another carrier had to leave
    /// the first with it: that makes more of it too.
    pub(super) fn is_moved(&mut self, t: u32, a: u64) {
        let by = match self.lock_word(a) {
            Word::Reserved { by } | Word::Learning { by, .. } => by,
            Word::Flat => None,
        };
        if by.is_some_and(|by| by != t) && self.monitors.is_held_by(a, self.owner(t)) {
            self.is_inflated(a);
        }
    }

    /// The other thread that it is kept for. That one has to be halted, and is then at rest.
    pub(super) fn is_reserved_for_another(&self, t: u32, a: u64) -> Option<u32> {
        match self.lock_word(a) {
            Word::Reserved { by: Some(by) } if by != t && !self.monitors.is_held_by(a, self.owner(t)) => Some(by),
            Word::Flat | Word::Learning { .. } | Word::Reserved { .. } => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The thresholds as OpenJ9 has them by default.
    #[test]
    fn a_classs_new_objects_begin_as_its_counters_say() {
        let mut c = Counters::default();
        assert_eq!(c.first(), Word::Learning { by: None, times: 0 });
        (0..9).for_each(|n| c.counts(true, Serial(100 + n)));
        assert_eq!(c.first(), Word::Learning { by: None, times: 0 });
        c.counts(true, Serial(200));
        assert_eq!(c.first(), Word::Reserved { by: None });
        // One cancelled for so few reserved: learning again, and after ten nothing of it.
        c.counts(false, Serial(300));
        assert_eq!(c.first(), Word::Learning { by: None, times: 0 });
        (0..9).for_each(|_| c.counts(false, Serial(400)));
        assert_eq!(c.first(), Word::Flat);
        // Each object keeps what it began as.
        let began: Vec<_> = [100, 199, 200, 299, 300, 399, 400].iter().map(|a| c.first_of(Serial(*a))).collect();
        let (learning, reserved) = (Word::Learning { by: None, times: 0 }, Word::Reserved { by: None });
        assert_eq!(began, [learning, learning, reserved, reserved, learning, learning, Word::Flat]);
    }

    /// Before one would overflow both are halved.
    #[test]
    fn the_counters_never_overflow() {
        let mut c = Counters { reserved: u16::MAX, cancelled: 100, ..Counters::default() };
        c.counts(true, Serial(0));
        assert_eq!((c.reserved, c.cancelled), (0x8000, 50));
    }
}
