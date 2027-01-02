//! Where the stack ends, the heap is full, or the system has no more threads. A stack ends by itself where that of a real
//! JVM's interpreter does, to within a call or two (`Stacks`); compiled code takes less or more of it, and another amount in each run.
//! The heap has the limit that a real JVM takes on such a machine, or the one that is set before the first step (`Jvm::heap`), as a
//! stack can have one in calls (`Jvm::stack`). And whoever drives lets one call, one object or one start fail (`Step::Fail`).
//!
//! As in HotSpot, a StackOverflowError comes on entry to a Java method, after all that its caller did and before anything
//! of its own; an OutOfMemoryError where something is made, after a look for room that clears soft references too.

use crate::disk::system::System;
use crate::guest::Stop;
use crate::jvm::agents::About;
use crate::jvm::collectors::is_collector;
use crate::jvm::launcher::{bytes, does_nothing, does_nothing_to_openj9};
use crate::jvm::link::NATIVE;
use crate::jvm::loaders::is_lambda;
use crate::jvm::mains::MainOf;
use crate::jvm::native::files::{label, Code};
use crate::jvm::thread::Frame;
use crate::jvm::{First, Flavour, If, Ins, Jvm, Kind, Method, Ref, Thread, Trouble, Width};
use serde::{Deserialize, Serialize};
use Ins::*;

/// The messages, HotSpot's.
pub(crate) const HEAP: &str = "Java heap space";
pub(crate) const ARRAY: &str = "Requested array size exceeds VM limit";
pub(crate) const THREADS: &str =
    "unable to create native thread: possibly out of memory or process/resource limits reached";
const DELAYED: &str = "Delayed StackOverflowError due to ReservedStackAccess annotated method";

const WARNING: &str =
    "OpenJDK 64-Bit Server VM warning: Potentially dangerous stack overflow in ReservedStackAccess annotated method";

/// So many OutOfMemoryErrors have a trace; the others for a full heap are one object for each message.
pub(crate) const ERRORS: u8 = 4;

/// How many calls deeper a method with `@ReservedStackAccess` may go. Simple: HotSpot has a page of 4 KB for it, some 25 to
/// 30 small frames of its interpreter.
const RESERVED: usize = 25;
/// The same where the stack is in bytes.
const RESERVED_BYTES: u32 = 4096;

const K: u32 = 1024;

const MEMORY: [&str; 5] = ["-Xmx", "-XX:MaxHeapSize=", "-XX:MaxDirectMemorySize=", "-XX:NewSize=", "-XX:MaxNewSize="];

/// How large the space for new objects is: altogether, and only on OpenJ9 to begin with and at most.
const NEW: [&str; 3] = ["-Xmn", "-Xmns", "-Xmnx"];

/// How many processors a JVM counts, whatever the machine has.
pub(crate) const PROCESSORS: &str = "ActiveProcessorCount";
/// How much memory HotSpot counts, and how much of what it counts the heap may have, in percent.
const COUNTED: &str = "MaxRAM";
const SHARE: &str = "MaxRAMPercentage";
/// OpenJ9's word for `DisableExplicitGC`.
const IGNORES_REQUESTS: &str = "-Xdisableexplicitgc";

/// The machine's memory. Nothing here fills it.
pub(crate) const RAM: u64 = 8 << 30;

/// Of a thread's stack on a real JVM, in bytes. A call takes `call`, a word for each local and for each operand that its
/// caller has below the arguments, and `monitor` for each that is held. Measured on HotSpot (x86-64, ARM of 64 and
/// 32 bits) and on OpenJ9, on Linux; read for the others.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(crate) struct Stack {
    /// What there is for calls. 0: no end.
    room: u32,
    call: u16,
    word: u8,
    /// What a call's words are rounded up to.
    rounds: u8,
    /// Of each monitor that the thread holds, and of a synchronized method, whether or not it holds its own yet.
    monitor: u8,
    synchronized: u8,
}

/// What a JVM has for each platform.
struct Stacks {
    /// The default, and the least that can be asked for.
    size: u32,
    least: u32,
    /// What no Java frame gets: guard pages, room for native code, and what is there before `main` or `run`.
    kept: u32,
    each: Stack,
    page: u32,
}

const NO_MEMORY: &str = "java/lang/OutOfMemoryError";
const NO_STACK: &str = "java/lang/StackOverflowError";
const THROWABLE: &str = "java/lang/Throwable";
const OBJECT: &str = "Ljava/lang/Object;";

/// What can fail: there isn't enough of it, or the system says no.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Fails {
    Stack,
    Heap,
    Start,
    /// See `os/faults.rs`.
    SystemCall,
}

impl std::str::FromStr for Fails {
    type Err = String;
    fn from_str(s: &str) -> Result<Fails, String> {
        Ok(match s {
            "stack" => Fails::Stack,
            "heap" => Fails::Heap,
            "start" => Fails::Start,
            "system call" => Fails::SystemCall,
            _ => return Err("stack, heap, start or system call".into()),
        })
    }
}

impl Kind {
    /// Statics aren't counted, though HotSpot has them in the Class object.
    pub(crate) fn is_in_heap(&self) -> bool {
        matches!(self, Kind::Instance | Kind::Array(_) | Kind::Lambda(_) | Kind::Mirror(_))
    }
}

/// An option that nobody gave isn't written out with a world.
pub(crate) fn are_unset(n: &[u64; 2]) -> bool {
    *n == [0; 2]
}

pub(crate) fn is_unset(size: &u64) -> bool {
    *size == 0
}

/// See [`Jvm::memory_option`].
pub(crate) fn is_of_memory(option: &str) -> bool {
    let is_value = |name: &&str| {
        option.strip_prefix("-XX:").and_then(|o| o.strip_prefix(*name)).is_some_and(|v| v.starts_with('='))
    };
    does_nothing(option)
        || does_nothing_to_openj9(option)
        || option == IGNORES_REQUESTS
        || is_collector(option)
        || [PROCESSORS, COUNTED, SHARE].iter().any(is_value)
        || MEMORY.iter().chain(&NEW).any(|m| option.starts_with(m))
}

impl Jvm {
    fn stacks(&self) -> Stacks {
        let of = |call, word, rounds, monitor| Stack { room: 0, call, word, rounds, monitor, synchronized: 0 };
        let (intel, arm) = (of(88, 8, 8, 16), of(96, 8, 16, 16));
        if self.flavour == Flavour::OpenJ9 {
            let each = Stack { synchronized: 8, ..of(24, 8, 8, 0) };
            return Stacks { size: K * K, least: 0, kept: 328, each, page: 4 * K };
        }
        let (size, least, kept, each, page) = match (self.system, &*self.architecture) {
            // Simple: other processors of 32 bits as ARM's, and POWER and RISC-V as the 64 bits of ARM.
            _ if self.width == Width::Bits32 => (320 * K, 64 * K, 32 * K + 5664, of(44, 4, 4, 8), 4 * K),
            (System::Windows, "aarch64") => (K * K, 136 * K, 96 * K + 7808, arm, 4 * K),
            (System::Windows, _) => (K * K, 88 * K, 48 * K + 6112, intel, 4 * K),
            (System::Mac, "aarch64") => (2 * K * K, 208 * K, 128 * K + 7808, arm, 16 * K),
            (System::Mac, _) => (K * K, 144 * K, 96 * K + 6112, intel, 4 * K),
            // Its frames were not measured: they are counted as ARM's.
            (_, "s390x") => (K * K, 128 * K, 96 * K + 7808, arm, 4 * K),
            (_, "amd64") => (K * K, 136 * K, 96 * K + 6112, intel, 4 * K),
            _ => (2040 * K, 168 * K, 96 * K + 7808, arm, 4 * K),
        };
        Stacks { size, least, kept, each, page }
    }

    /// The bytes of stack that a thread has if nobody says otherwise.
    pub(crate) fn usual_stack(&self) -> u32 {
        if self.stack_size > 0 {
            self.stack_size
        } else {
            self.stacks().size
        }
    }

    /// That of a thread that begins now, by what it was made with.
    pub(crate) fn stack_of(&self, asked: Stack) -> Stack {
        let s = self.stacks();
        let usual = self.usual_stack();
        let size = match asked.room {
            0 => usual,
            // It hands on the default.
            _ if self.flavour == Flavour::OpenJ9 => usual,
            asks => asks.max(s.least).next_multiple_of(s.page),
        };
        // The JDK's own calls below `main` or `run`, some four with twenty words, were measured as used before. Here they are
        // counted like all others.
        let counted = 4 * s.each.call as u32 + 20 * s.each.word as u32;
        Stack { room: size.saturating_sub(s.kept.saturating_sub(counted)).max(1), ..s.each }
    }

    /// `-Xss`, in bytes.
    pub(crate) fn has_stacks_of(&mut self, size: u64) -> Result<(), String> {
        let least = self.stacks().least;
        if size > 0 && size < least as u64 {
            let least = least / K;
            return Err(format!("The Java thread stack size specified is too small. Specify at least {least}k"));
        }
        self.stack_size = size.min(K as u64 * K as u64) as u32;
        Ok(())
    }

    /// The most bytes of objects that there were at one time. The same run gives the same number. What nobody can reach
    /// counts until a look for room.
    pub fn heap_at_most(&self) -> u64 {
        self.most_used
    }

    pub fn fits(&self, size: u64) -> bool {
        // There is never room for the most: it is how whoever drives lets it fail.
        size != u64::MAX && self.used.saturating_add(size) <= self.heap_limit() && self.is_in_time(size)
    }

    /// So many new bytes still go before the next collection. The first object after one always does.
    fn is_in_time(&self, size: u64) -> bool {
        let new = self.used.saturating_sub(self.collected.old);
        let space = self.new_space();
        space == 0 || new == 0 || new.saturating_add(size) <= space
    }

    /// After how many bytes of new objects the heap is collected, if an option says so. As seen on a Semeru: under gencon half of the
    /// size is for objects that survive, `balanced` heeds only the size to begin with, and the others have no such space.
    pub(crate) fn new_space(&self) -> u64 {
        let (new, first) = (self.new_generation, self.nursery[0]);
        match (self.flavour, self.collector().option) {
            (Flavour::HotSpot, _) => new,
            (_, "gencon") => new.max(first) / 2,
            (_, "balanced") => first,
            _ => 0,
        }
    }

    fn has_new_size(&mut self, which: usize, bytes: u64) -> Result<(), String> {
        match which {
            0 => self.new_generation = bytes,
            _ => self.nursery[which - 1] = bytes,
        }
        // `-Xmn` is both of the others at once.
        if let Some(other) = (1..3).find(|o| self.new_generation > 0 && self.nursery[o - 1] > 0) {
            return Err(format!("-Xmn and {} cannot both be specified", NEW[other]));
        }
        self.has_limits(self.stack, self.heap);
        Ok(())
    }

    /// How many bytes of objects there can be. If nobody says it, a quarter of the machine's memory, as both JVMs take it; one of 32
    /// bits counts 4 GB at most.
    pub(crate) fn heap_limit(&self) -> u64 {
        if self.heap > 0 {
            return self.heap;
        }
        let ram = if self.width == Width::Bits32 { RAM.min(4 << 30) } else { RAM };
        // OpenJ9 takes no notice of it.
        let said = self.value_given(COUNTED).filter(|_| self.flavour == Flavour::HotSpot);
        let counted = said.and_then(bytes).filter(|n| *n > 0).map_or(ram, |n| n.min(ram));
        match self.value_given(SHARE).and_then(|v| v.parse::<f64>().ok()) {
            Some(percent) => ((counted as f64 * percent / 100.0) as u64).max(1 << 20),
            None => counted / 4,
        }
    }

    /// Whether `System.gc()` does nothing.
    pub(crate) fn ignores_requests(&self) -> bool {
        let is_so = |text: &String| match text.as_str() {
            IGNORES_REQUESTS | "-XX:+DisableExplicitGC" => Some(true),
            "-XX:-DisableExplicitGC" => Some(false),
            _ => None,
        };
        self.given.iter().rev().find_map(is_so).unwrap_or(false)
    }

    /// So many processors it counts.
    pub(crate) fn counted_processors(&self) -> u32 {
        self.value_given(PROCESSORS).and_then(|n| n.parse().ok()).filter(|n| *n > 0).unwrap_or(self.processors)
    }

    /// An option that says how much memory there is, or that changes nothing here. None: it is another one.
    pub(crate) fn memory_option(&mut self, text: &str) -> Option<Result<(), String>> {
        if does_nothing(text) {
            return Some(Ok(()));
        }
        let is_openj9 = self.flavour == Flavour::OpenJ9;
        if does_nothing_to_openj9(text) || text == IGNORES_REQUESTS {
            return Some(if is_openj9 { Ok(()) } else { Err(format!("not an option that this JVM has: {text}")) });
        }
        if let Some((name, value)) = text.strip_prefix("-XX:").and_then(|o| o.split_once('=')) {
            let is_fine = match name {
                PROCESSORS => Some(value.parse::<u32>().is_ok()),
                COUNTED => Some(bytes(value).is_some()),
                SHARE => Some(value.parse::<f64>().is_ok_and(|p| (0.0..=100.0).contains(&p))),
                _ => None,
            };
            if let Some(is_fine) = is_fine {
                return Some(if is_fine {
                    Ok(())
                } else {
                    Err(format!("Improperly specified VM option '{name}={value}'"))
                });
            }
        }
        if is_collector(text) {
            return Some(self.collector_option(text));
        }
        let size = |n: &str| bytes(n).filter(|n| *n > 0).ok_or(format!("no number of bytes: {text}"));
        if let Some(n) = text.strip_prefix(MEMORY[0]).or(text.strip_prefix(MEMORY[1])) {
            return Some(size(n).map(|n| self.has_limits(self.stack, n)));
        }
        if let Some(n) = MEMORY[3..].iter().find_map(|o| text.strip_prefix(o)) {
            // OpenJ9 takes no notice of these.
            return Some(size(n).and_then(|n| if is_openj9 { Ok(()) } else { self.has_new_size(0, n) }));
        }
        let known = if is_openj9 { 3 } else { 1 };
        if let Some((which, n)) = (0..known).rev().find_map(|i| Some((i, text.strip_prefix(NEW[i])?))) {
            return Some(size(n).and_then(|n| self.has_new_size(which, n)));
        }
        let n = text.strip_prefix(MEMORY[2])?;
        // 0 is as if nobody said it.
        Some(bytes(n).ok_or(format!("no number of bytes: {text}")).map(|n| {
            self.direct = n;
            self.options.push(("sun.nio.MaxDirectMemorySize".into(), n.to_string()));
        }))
    }

    /// Whether a frame of this method is one on a real JVM's stack, too. The JDK would have made a class for a lambda.
    fn is_real(&self, method: u32) -> bool {
        let m = &self.methods[method as usize];
        m.member.is_some() || is_lambda(&m.name)
    }

    fn is_reserved(&self, method: u32) -> bool {
        self.flavour.heeds_reserved_stack && self.member_of(&self.methods[method as usize]).is_some_and(|m| m.reserved)
    }

    /// The classes and the texts of these errors are there before the first of them. Simple: the texts are interned.
    pub(crate) fn prepares_errors(&mut self) -> Vec<Ins> {
        let classes = [NO_MEMORY, NO_STACK].map(|c| [self.refer(Ref::Mirror(c.into())), InitClass]);
        let texts = [HEAP, ARRAY, DELAYED].map(|t| [self.refer(Ref::Text(t.into())), Pop(1)]);
        classes.into_iter().chain(texts).flatten().collect()
    }

    /// The OutOfMemoryError for this message, of those that have been kept ready: no room is asked for. True if it has no
    /// trace yet.
    pub(crate) fn error(&mut self, message: i64) -> Result<(i64, bool), Trouble> {
        let text = self.literal(message)?.to_string();
        if self.errors > 0 {
            self.errors = self.errors.saturating_sub(self.version.errors_for_one);
            return Ok((self.unmade(NO_MEMORY), true));
        }
        Ok((self.shared(&text, NO_MEMORY), false))
    }

    /// One that no constructor saw.
    fn unmade(&mut self, class: &str) -> i64 {
        let c = self.class_names[class];
        self.make(c, self.classes[c as usize].size as u64, Kind::Instance)
    }

    fn shared(&mut self, name: &str, class: &str) -> i64 {
        if let Some(e) = self.last_errors.get(name) {
            return *e;
        }
        let e = self.unmade(class);
        self.last_errors.insert(name.into(), e);
        e
    }

    pub(crate) fn shared_error(&mut self, of_stack: bool) -> i64 {
        if of_stack {
            self.shared(NO_STACK, NO_STACK)
        } else {
            self.shared(HEAP, NO_MEMORY)
        }
    }

    /// Adds: the shared error that is like the one in local 0 is the answer, or it goes on there. Uses label 2.
    pub(crate) fn shares_error(&mut self, code: &mut Code, otherwise: u32) {
        let text = self.refer(Ref::Text(HEAP.into()));
        let put = self.put(THROWABLE, "detailMessage", "Ljava/lang/String;");
        let mut is = |class: &str| self.refer(Ref::InstanceOf(class.into()));
        let (stack, heap) = (is(NO_STACK), is(NO_MEMORY));
        code.add(&[Local(0), stack, If(self::If::Eq, label(2)), Shared(true), ReturnValue]).mark(2);
        code.add(&[Local(0), heap, If(self::If::Eq, otherwise), Shared(false), Dup(1, 0), text, put, ReturnValue]);
    }

    /// What is thrown is in local 0, its trace's length in local 1. No constructor runs, so nothing can be suppressed by it.
    fn throws_what_is_made(&mut self, code: &mut Code, message: Option<&str>) {
        if let Some(m) = message {
            code.add(&[
                Local(0),
                self.refer(Ref::Text(m.into())),
                self.put(THROWABLE, "detailMessage", "Ljava/lang/String;"),
            ]);
        }
        code.add(&[Local(1), If(self::If::Eq, label(0))]);
        if self.is_semeru {
            code.add(&[Local(0), Local(0), self.put(THROWABLE, "walkback", OBJECT)]).mark(0);
        } else {
            code.add(&[Local(0), Local(0), self.put(THROWABLE, "backtrace", OBJECT)]);
            code.add(&[Local(0), Local(1), self.put(THROWABLE, "depth", "I")]).mark(0);
        }
        // HotSpot forgets the bindings of scoped values then; who asks for one looks through the stack again.
        if self.version.has_scoped_values {
            code.add(&[CurrentThread, Const(0), self.put("java/lang/Thread", "scopedValueBindings", OBJECT)]);
        }
        code.add(&[Local(0), Throw]);
    }

    /// The method that throws the OutOfMemoryError with this message.
    pub(crate) fn exhausted(&mut self, message: &str) -> u32 {
        let name = format!("throw {NO_MEMORY}: {message}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let text = self.refer(Ref::Text(message.into()));
        let is_hotspot = self.flavour == Flavour::HotSpot;
        let is_on = |option: &str| self.is_given(option) == Some(true);
        let ends = match () {
            _ if is_hotspot && is_on("CrashOnOutOfMemoryError") => Some(("Aborting", 134)),
            _ if is_on("ExitOnOutOfMemoryError") => Some(("Terminating", 3)),
            _ => None,
        };
        if let Some((what, status)) = ends {
            // OpenJ9 writes files about it, and says where they are.
            let says = is_hotspot.then(|| {
                self.texts.push(format!("{what} due to java.lang.OutOfMemoryError: {message}\n"));
                Agents(About::Prints(self.texts.len() as u32 - 1))
            });
            let ends = [Const(status), Sys(crate::jvm::native::sys::Sys::End), Return];
            return self.made(&name, 0, 2, says.into_iter().chain(ends).collect());
        }
        let mut code = Code::new(&[text, Exhausted, SetLocal(1), SetLocal(0)]);
        self.throws_what_is_made(&mut code, Some(message));
        self.made(&name, 0, 2, code.end())
    }

    /// The method that throws a StackOverflowError. It is given the method that there was no room for, or 0.
    pub(crate) fn overflowed(&mut self, delayed: bool) -> u32 {
        let name = format!("throw {NO_STACK}{}", if delayed { ", delayed" } else { "" });
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let new = self.refer(Ref::New(NO_STACK.into()));
        let mut code = Code::new(&[new, Dup(1, 0), Local(0), Overflowed, SetLocal(1), SetLocal(0)]);
        self.throws_what_is_made(&mut code, delayed.then_some(DELAYED));
        self.made(&name, 1, 2, code.end())
    }
}

impl Stack {
    /// Of a thread that hasn't begun: what it was made with. 0: the usual size.
    pub(crate) fn asked(bytes: u64) -> Stack {
        Stack { room: bytes.min(u32::MAX as u64 / 2) as u32, ..Stack::default() }
    }

    /// What a call takes with so many slots.
    fn takes(&self, m: &Method, slots: usize) -> u32 {
        let of_synchronized = if m.flags & 0x20 != 0 { self.synchronized as u32 } else { 0 };
        self.call as u32 + of_synchronized + (slots as u32 * self.word as u32).next_multiple_of(self.rounds as u32)
    }
}

/// The type that a method returns, as its descriptor has it. Empty: it has none, and is the JVM's own.
fn returns_of(m: &Method) -> std::sync::Arc<str> {
    m.name.rsplit_once(')').map_or("", |(_, returns)| returns).into()
}

impl Thread {
    /// What the frames take below one that begins at this slot, on a real JVM's stack.
    pub(crate) fn below(&self, jvm: &Jvm, base: usize) -> u32 {
        let Some(f) = self.frames.last() else { return 0 };
        let own = if jvm.is_real(f.method) {
            self.stack.takes(&jvm.methods[f.method as usize], base - f.base as usize)
        } else {
            0
        };
        f.below + own
    }

    /// What the frames take before a call of this method, and whether that leaves too little for it.
    fn stack_for(&self, jvm: &Jvm, method: u32) -> (u32, bool) {
        let m = &jvm.methods[method as usize];
        let below = self.below(jvm, self.slots.len() - m.arguments as usize);
        if !jvm.is_real(method) {
            return (below, false);
        }
        let full = if jvm.stack > 0 {
            let most = jvm.stack as usize + if self.reserved.is_some() { RESERVED } else { 0 };
            self.frames.len() >= most && self.frames.iter().filter(|f| jvm.is_real(f.method)).count() >= most
        } else {
            let s = &self.stack;
            let room = s.room + if self.reserved.is_some() { RESERVED_BYTES } else { 0 };
            s.room > 0 && below + s.takes(m, m.locals as usize) + self.held * s.monitor as u32 > room
        };
        (below, full)
    }

    /// What the frames take before a call of this method, if there is enough left for it.
    pub(crate) fn has_room(&self, jvm: &Jvm, method: u32) -> Option<u32> {
        let (below, full) = self.stack_for(jvm, method);
        (!full).then_some(below)
    }

    /// Asked on entry to every method. Answers what is below it. The JVM's own frames have no part in it.
    pub(crate) fn enough_stack(&mut self, jvm: &Jvm, method: u32) -> Result<u32, Trouble> {
        let (below, full) = self.stack_for(jvm, method);
        if !jvm.is_real(method) || !std::mem::take(&mut self.fails) && !full {
            return Ok(below);
        }
        // A thread that carries a virtual one has no such reserve.
        if self.reserved.is_none() && !self.entries.iter().any(|e| e.is_virtual) {
            let all = self.frames.iter().map(|f| f.method).chain([method]).enumerate();
            let all: Vec<_> = all.filter(|(_, m)| jvm.is_reserved(*m)).collect();
            // The outermost: all of it is to be finished.
            if let Some((outermost, _)) = all.first() {
                self.reserved = Some(*outermost as u32);
                let says = all.iter().rev().zip(1..).map(|((_, m), n)| {
                    let m = &jvm.methods[*m as usize].name;
                    let (class, rest) = m.split_at(m.find('.').unwrap_or(0));
                    format!("{WARNING} {}{rest} [{n}]\n", class.replace('/', "."))
                });
                self.first = Some(First::Say(1, says.collect()));
                return Ok(below);
            }
        }
        Err(Trouble::Overflow(method))
    }

    /// Whether the innermost frame, which is through, is the one that the end of the stack had to wait for.
    pub(crate) fn was_reserved(&mut self) -> bool {
        let is = self.reserved.is_some_and(|n| n as usize + 1 == self.frames.len());
        if is {
            self.reserved = None;
        }
        is
    }

    /// Its frames for a trace, the innermost first; in a virtual thread, not its carrier's.
    fn frames_of_trace<'a>(&'a self, jvm: &'a Jvm) -> impl Iterator<Item = (u32, u32)> + 'a {
        let carriers = self.entries.iter().rev().find(|e| e.is_virtual).map_or(0, |e| e.frame as usize + 1);
        let all = self.frames[carriers..].iter().rev();
        // Where a frame's call is: before the next instruction.
        all.flat_map(|f| jvm.frames_in(f.method, f.at.saturating_sub(1)).rev())
    }

    /// The same for an OutOfMemoryError that HotSpot has kept ready: the room for its trace is there too, for so many
    /// frames, and nobody looks which are hidden.
    pub(crate) fn keep_prepared_trace(&self, jvm: &mut Jvm, e: i64) -> i64 {
        const ROOM: usize = 32;
        let all = self.frames_of_trace(jvm).filter(|f| jvm.is_told(f.0, true) || jvm.is_lambdas(f.0));
        let trace: Vec<_> = all.take(ROOM).collect();
        let depth = trace.len() as i64;
        jvm.traces.insert(e, trace);
        jvm.hidden_tops.remove(&e);
        depth
    }

    /// Keeps where the thread is, for this exception; first a method that it was about to enter. Answers the length.
    pub(crate) fn keep_trace(&self, jvm: &mut Jvm, e: i64, first: Option<u32>) -> Result<i64, Trouble> {
        let above = jvm.class_of(e)?.all.clone();
        // Not the JVM's own frames, nor the exception's own making.
        let own: &Jvm = jvm;
        let all = self.frames_of_trace(own);
        // OpenJ9 looks for a native method before it has a frame. That of the start of a thread isn't told either.
        let without = ["java/lang/UnsatisfiedLinkError", "java/lang/IllegalThreadStateException"];
        let of_them = |n: &str| own.class_names.get(n).is_some_and(|c| above.contains(c));
        let in_no_library = own.flavour == Flavour::OpenJ9 && without.into_iter().any(of_them);
        const NULL: &str = "java/lang/NullPointerException";
        let is_null = &*jvm.class_of(e)?.name == NULL;
        let made = |m: &Method| {
            let of = |n| m.name.contains(n) && above.contains(&m.class);
            let fills = match own.flavour {
                Flavour::HotSpot => true,
                // It leaves out no Java method that fills it in but Throwable's, and that of the class itself.
                Flavour::OpenJ9 => {
                    let own = m.name.starts_with("java/lang/Throwable.");
                    own || m.flags & NATIVE != 0 || is_null && m.name.starts_with(NULL)
                }
            };
            fills && of(".fillInStackTrace(") || of(".<init>(") || in_no_library && m.flags & NATIVE != 0
        };
        let is_real = |f: &(u32, u32)| jvm.is_told(f.0, true) || jvm.is_lambdas(f.0);
        let real = first.map(|m| (m, 0)).into_iter().chain(all).filter(is_real);
        let mut trace = real.skip_while(|f| made(&jvm.methods[f.0 as usize])).peekable();
        let is_hidden = trace.peek().is_some_and(|f| !jvm.is_told(f.0, false));
        let trace = trace.filter(|f| jvm.is_told(f.0, false));
        let trace: Vec<_> = trace.take(jvm.flavour.frames_of_a_trace()).collect();
        let depth = trace.len() as i64;
        jvm.traces.insert(e, trace);
        if is_hidden {
            jvm.hidden_tops.insert(e);
        } else {
            jvm.hidden_tops.remove(&e);
        }
        Ok(depth)
    }

    pub fn can_fail(&self, jvm: &Jvm) -> Option<Fails> {
        if !self.is_at_its_own(jvm) {
            return None;
        }
        let ins = self.instruction(jvm);
        match ins {
            New(_) | NewArray(_) | NewLike | Lambda(..) => Some(self::Fails::Heap),
            Ins::Fails => Some(self::Fails::Start),
            Call(m) | CallDirect(m) | Linked(m, _) | LinkedOn(m, _) if !jvm.is_real(m) => None,
            Call(_)
            | CallDirect(_)
            | Linked(..)
            | LinkedOn(..)
            | CallVirtual(..)
            | CallInterface(..)
            | Jump(_)
            | CallMain
            | Main(MainOf::Constructor | MainOf::Call) => Some(self::Fails::Stack),
            _ => None,
        }
    }

    /// Whether it stands before an instruction, or before the lock of a method that it enters: not within something, and it waits
    /// for nothing that it is on a list for.
    fn is_at_an_instruction(&self, jvm: &Jvm) -> Result<bool, Stop> {
        use crate::guest::Request::*;
        let Some(f) = self.frames.last().filter(|_| !self.begins && self.first.is_none()) else { return Ok(false) };
        Ok(f.enters || matches!(self.next(jvm)?, Own | Load { .. } | Store { .. } | Swap(_)))
    }

    /// The type that the method returns in which it could return now, as a descriptor has it. None: it can't.
    pub fn could_return(&self, jvm: &Jvm) -> Result<Option<String>, Stop> {
        if !self.is_at_an_instruction(jvm)? || self.has_locked_in_a_block() {
            return Ok(None);
        }
        let returns = returns_of(&jvm.methods[self.frames.last().expect("a frame").method as usize]);
        Ok(Some(returns).filter(|r| !r.is_empty()).map(|r| r.to_string()))
    }

    /// It goes on in a copy of the method that has nothing but a return with this value, where [`Thread::could_return`]. A
    /// synchronized method that it hasn't got the lock of yet does without it.
    pub fn returns_instead(&mut self, jvm: &mut Jvm, value: i64) -> Result<bool, Stop> {
        let Some(returns) = self.could_return(jvm)? else { return Ok(false) };
        let f = self.frame();
        if std::mem::take(&mut f.enters) {
            f.monitor = 0;
        }
        let ins = match &*returns {
            "V" => Ins::Return,
            "J" | "D" => Ins::ReturnWide,
            _ => Ins::ReturnValue,
        };
        match ins {
            Ins::Return => {}
            Ins::ReturnWide => self.slots.extend([value, 0]),
            _ => self.slots.push(value),
        }
        self.found = None;
        let f = *self.frames.last().expect("a frame");
        let m = &jvm.methods[f.method as usize];
        let bytecode = m.bytecode.get(f.at as usize).map_or(vec![], |b| vec![*b; 2]);
        // Not its first instruction: the thread doesn't stand at the beginning of the method any more.
        let copy = Method { code: vec![Ins::Goto(1), ins], bytecode, handlers: vec![], ..m.clone() };
        jvm.methods.push(copy);
        let method = jvm.methods.len() as u32 - 1;
        *self.frame() = Frame { method, at: 1, again: false, ..f };
        Ok(true)
    }

    /// The method at whose beginning it is, and the arguments. None: it is somewhere else, or in a constructor.
    pub fn whole_call(&self, jvm: &Jvm) -> Result<Option<(u32, Vec<i64>)>, Stop> {
        if !self.is_at_an_instruction(jvm)? {
            return Ok(None);
        }
        let f = self.frames.last().expect("a frame");
        let m = &jvm.methods[f.method as usize];
        let has_begun = f.at != 0 || self.found.is_some() || f.monitor != 0 && !f.enters;
        if has_begun || m.member.is_none() || m.name.contains(".<") {
            return Ok(None);
        }
        let base = f.base as usize;
        Ok(Some((f.method, self.slots[base..base + m.arguments as usize].to_vec())))
    }

    /// Where [`Thread::whole_call`]: the call is made twice, one after the other, with the same arguments, and returns what the
    /// second does. If the first throws something, that is all. False: it isn't there.
    pub fn calls_twice(&mut self, jvm: &mut Jvm) -> Result<bool, Stop> {
        let Some((method, arguments)) = self.whole_call(jvm)? else { return Ok(false) };
        let (drops, returns) = match &*returns_of(&jvm.methods[method as usize]) {
            "V" => (None, Ins::Return),
            "J" | "D" => (Some(Ins::Pop(2)), Ins::ReturnWide),
            _ => (Some(Ins::Pop(1)), Ins::ReturnValue),
        };
        let calls = || (0..arguments.len() as u16).map(Ins::Local).chain([Ins::Call(method)]);
        let code = calls().chain(drops).chain(calls()).chain([returns]).collect();
        self.calls_instead(jvm, method, "twice", &arguments, code)
    }

    /// At the beginning of a method that returns nothing, such as `Thread.run`: it makes this call in its place, and nobody has
    /// what that returns. False: it isn't there.
    pub fn takes_call(&mut self, jvm: &mut Jvm, method: u32, arguments: &[i64]) -> Result<bool, Stop> {
        let Some((own, _)) = self.whole_call(jvm)? else { return Ok(false) };
        if &*returns_of(&jvm.methods[own as usize]) != "V" {
            return Ok(false);
        }
        let drops = match &*returns_of(&jvm.methods[method as usize]) {
            "V" => None,
            "J" | "D" => Some(Ins::Pop(2)),
            _ => Some(Ins::Pop(1)),
        };
        let calls = (0..arguments.len() as u16).map(Ins::Local).chain([Ins::Call(method)]);
        let code = calls.chain(drops).chain([Ins::Return]).collect();
        self.calls_instead(jvm, method, "by another thread", arguments, code)
    }

    /// In place of the call that it is in, one of a method of the JVM's own with this code, which calls `method`.
    fn calls_instead(
        &mut self,
        jvm: &mut Jvm,
        method: u32,
        how: &str,
        arguments: &[i64],
        code: Vec<Ins>,
    ) -> Result<bool, Stop> {
        let m = &jvm.methods[method as usize];
        let (name, class) = (format!("{} {how}", m.name), m.class);
        let own = match jvm.method_names.get(name.as_str()) {
            Some(m) => *m,
            None => {
                let n = arguments.len() as u32;
                let made = jvm.made(&name, n, n, code);
                jvm.methods[made as usize].class = class;
                made
            }
        };
        let before = self.clone();
        let f = self.frames.pop().expect("a frame");
        self.slots.truncate(f.base as usize);
        self.slots.extend(arguments.iter().copied());
        match self.call(jvm, own) {
            Ok(()) => Ok(true),
            Err(trouble) => {
                *self = before;
                match trouble {
                    super::thread::Trouble::Stop(s) => Err(s),
                    _ => Ok(false),
                }
            }
        }
    }

    /// Throws an exception in place of the instruction that it stands before. The class is found as the method would find it,
    /// and made by its constructor with a message, or with nothing. False, and nothing was done: it waits, or has yet to enter
    /// the method.
    pub fn throw(&mut self, jvm: &mut Jvm, class: &str, message: Option<String>) -> Result<bool, Stop> {
        let Some(f) = self.frames.last() else { return Ok(false) };
        if f.enters || !self.is_at_an_instruction(jvm)? {
            return Ok(false);
        }
        let known = |name: &str| jvm.class_names.get(name).copied();
        if let (Some(class), Some(throwable)) = (known(class), known(THROWABLE)) {
            if !jvm.is_a(class, throwable) {
                return Ok(false);
            }
        }
        let throws = jvm.thrower_for(f.method, class, message);
        let before = self.clone();
        // As if the instruction had been taken: the handlers around it are asked, and the trace has its line.
        self.frame().at += 1;
        match self.call(jvm, throws) {
            Ok(()) => Ok(true),
            Err(trouble) => {
                *self = before;
                match trouble {
                    super::thread::Trouble::Stop(s) => Err(s),
                    _ => Ok(false),
                }
            }
        }
    }

    /// Lets that fail which it stands before. False, and nothing was done: it came to something else, as a call of null.
    pub fn fail(&mut self, jvm: &mut Jvm, t: u32) -> Result<bool, Stop> {
        if self.can_fail(jvm) == Some(self::Fails::Heap) {
            self.first = Some(First::Room(u64::MAX));
            return Ok(true);
        }
        // The call may have linked the method before it turns out that it can't fail there.
        let before = (self.clone(), jvm.clone());
        self.fails = true;
        let done = self.done(jvm, t, crate::guest::Answer::Own);
        let failed = !self.fails;
        if !failed || done.is_err() {
            (*self, *jvm) = before;
        }
        done.map(|_| failed)
    }
}
