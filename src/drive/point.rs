//! Places in a program: where a thread is to stop.

use crate::drive::inspect::Inspects;
use crate::drive::Who;
use crate::guest::{Request, Stop};
use crate::jvm::heap::{Kind, Serial};
use crate::jvm::link::ABSTRACT;
use crate::jvm::loaders::{shown, told};
use crate::jvm::native::sys::Sys;
use crate::jvm::thread::First;
use crate::jvm::{Ins, Jvm, Method};
use crate::memory::Swap;
use crate::net::sockets::Socket;
use crate::os::{Body, Process, Program, Thing};
use crate::world::{Step, World};
use std::cell::RefCell;
use std::collections::HashMap;

/// A place in a program where a thread is to stop. A class is named with its package or without, with dots or slashes.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Point {
    /// Before the first instruction of a method: `Class.method`, or with a descriptor for one of several. Of a method without
    /// code, an interface's for example, it is each that implements it.
    Method(String),
    /// Before the first instruction of a line, in a method or anywhere in a class.
    Line(String, u16),
    /// Before the first instruction of a line of a source file, `com/acme/Till.java`, in whatever class it is.
    Source(String, u16),
    /// Before the instruction that is so far into a method's bytes, as `javap -c` numbers them.
    Instruction(String, u16),
    /// Before a step that has to do with this place: `Class.field`, of whatever object, by the name of its own class or
    /// of one above that; or `Class[]`, an element of such an array. And only if the step is one of
    /// that kind, if that isn't empty: load, store, swap, lock, try lock, unlock, wait, notify and so on; or `changes`, a store
    /// or swap that puts another value there than the last that the thread can see.
    Place(String, String),
    /// Before a step whose description has this text.
    Text(String),
    /// Before an object of this class is made, or an array of it with `[]`: there `Step::Fail` lets it fail.
    New(String),
    /// Before the very first step of a thread with this name; or of any thread, if it is empty.
    Begins(String),
    /// Before a step of a thread that is about a thread: one with this name, or any, if it is empty.
    Thread(ThreadStep, String),
    /// The thread is gone, on this run if the point isn't for certain threads.
    Ends,
    /// A thread has just written to its machine's console, and in what that says since the run began is this text. Of the machine
    /// with this number, or any.
    Says(Option<u32>, String),
    /// Where the source goes on for a thread that was so many calls deep at this line: another line of the same call or of
    /// one that called it; or of one that it calls, too. Where there is no line, it goes on. With no line given it is
    /// wherever the next instruction is. In classes of these names, with a `*` at an end, it goes on too.
    Next { deep: usize, line: Option<u16>, goes: StepScope, without: Vec<String> },
    /// Before this instruction, by its place in the class file's bytes, of a method of this process by its number.
    Code((u32, u32), u32, u16),
    /// A class of one of these names has just been defined, by this thread: nothing of it has run. With a `*` at an end.
    Defines(Vec<String>),
    /// Before an exception is thrown, by an instruction or by the JVM.
    Throws,
    /// Before a method returns by an instruction: `Class.method`, as for [`Point::Method`]. What it returns, if anything,
    /// is the thread's top operand then. A method that an exception leaves doesn't return.
    Returns(String),
    /// Before the first instruction of a method, as [`Point::Method`], when the method that called it is the second.
    CalledFrom(String, String),
    /// Before an instruction throws an exception of this class or of one below it.
    ThrowsOf(String),
    /// Before a thread reads from a connection, or writes to one: one with this port at either end, or any.
    Socket { writes: bool, port: Option<u16> },
    /// Before a call that changes a file whose path begins so, or makes, renames or removes it.
    ChangesFile(String),
    /// The thread can't go on by itself: it waits for a lock, a notice, another thread, a system call or a time. With a name,
    /// only for a monitor or a lock of this class, or of one within it, as `ReentrantLock$NonfairSync` is.
    Blocks(String),
    /// Before it allocates memory outside the heap: so many bytes, or any number. Also before it maps a file.
    Allocates(Option<u64>),
    /// Before it frees the block at this address, or any; or takes such a mapping away. The address may be a wrong one.
    Frees(Option<u64>),
    /// At a safepoint, while the thread has an object of this class, or of one below it, only in locals that nothing reads
    /// again. Without a name: any object.
    DeadLocal(String),
    /// Before the first instruction of a method that is so many calls deep or deeper.
    Depth(usize),
    /// Before a load, a store, a swap, a system call or a free that has to do with the block at this address, or with any.
    UsesMemory(Option<u64>),
    /// Before the first instruction of whatever line, but not in classes of these names, with a `*` at an end.
    AnyLine(Vec<String>),
    /// Wherever it stands.
    Any,
}

impl Point {
    /// Whether the thread's place in its code says all about it, whatever the thread has done there already: of an instruction that
    /// takes several steps, each is at this point or none.
    pub(super) fn is_by_position(&self) -> bool {
        use Point::*;
        matches!(
            self,
            Method(_)
                | Line(..)
                | Source(..)
                | Instruction(..)
                | Next { .. }
                | Code(..)
                | Returns(_)
                | CalledFrom(..)
                | Depth(_)
                | AnyLine(_)
        )
    }
}

/// What a [`Point::Thread`] is before.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum ThreadStep {
    Parks,
    Unparks,
    Interrupts,
    Starts,
}

impl ThreadStep {
    const ALL: [(&str, ThreadStep); 4] = [
        ("parks", ThreadStep::Parks),
        ("unparks", ThreadStep::Unparks),
        ("interrupts", ThreadStep::Interrupts),
        ("starts", ThreadStep::Starts),
    ];

    fn of(word: &str) -> Option<ThreadStep> {
        ThreadStep::ALL.iter().find(|(w, _)| *w == word).map(|(_, step)| *step)
    }

    fn word(self) -> &'static str {
        ThreadStep::ALL.iter().find(|(_, step)| *step == self).expect("all are there").0
    }
}

/// How far a [`Point::Next`] goes.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum StepScope {
    Into,
    Over,
    /// To the caller, in the middle of its line.
    Out,
}

impl std::str::FromStr for StepScope {
    type Err = String;

    fn from_str(s: &str) -> Result<StepScope, String> {
        match s {
            "over" => Ok(StepScope::Over),
            "into" => Ok(StepScope::Into),
            "out" => Ok(StepScope::Out),
            _ => Err(format!("{s}: expected `over`, `into`, or `out`")),
        }
    }
}

/// `java.*`, `*.Main` or `a.Main`; and `*`.
pub(crate) fn is_like(name: &str, pattern: &str) -> bool {
    match (pattern.strip_prefix('*'), pattern.strip_suffix('*')) {
        (Some(end), _) => name.ends_with(end),
        (_, Some(start)) => name.starts_with(start),
        _ => name == pattern,
    }
}

/// A process's methods that a point is about, each looked at once: none, or at which instructions.
pub(super) type Known = HashMap<(u32, u32, u32), Option<Vec<bool>>>;

/// Which of a process's methods no point is in: each looked at once.
#[derive(Default)]
pub(super) struct Free(HashMap<(u32, u32), Vec<Option<bool>>>);

impl Free {
    pub(super) fn is_in_none(
        &mut self,
        points: &[(Vec<Who>, Point)],
        jvm: &Jvm,
        (m, p, method): (u32, u32, u32),
    ) -> bool {
        let all = self.0.entry((m, p)).or_default();
        if all.len() <= method as usize {
            all.resize(jvm.methods.len().max(method as usize + 1), None);
        }
        *all[method as usize].get_or_insert_with(|| points.iter().all(|(_, point)| point.within(jvm, method).is_none()))
    }
}

/// The places of points that a load or a store can be at. What is asked of each address is found out once for each class and field.
pub(super) struct Places {
    points: Vec<Point>,
    known: RefCell<NearBy>,
}

/// By process, class, whether it is a static field, and where it is in the object.
pub(super) type NearBy = HashMap<((u32, u32), u32, bool, u32), bool>;

impl Places {
    /// None: a point asks for something else of each load or store.
    pub(super) fn of<'a>(points: impl Iterator<Item = &'a Point> + Clone) -> Option<Places> {
        let others = |p: &Point| !matches!(p, Point::Place(..)) && !p.is_at_marks().1;
        if points.clone().any(&others) {
            return None;
        }
        // Nobody loads or stores a monitor, and a swap is never one of many steps in one go.
        let is_access =
            |p: &Point| matches!(p, Point::Place(_, kind) if matches!(&**kind, "" | "load" | "store" | "changes"));
        let points = points.filter(|p| is_access(p)).cloned().collect();
        Some(Places { points, known: RefCell::default() })
    }

    /// To be kept in a world, which several threads may look at.
    pub(super) fn kept(self) -> (Vec<Point>, NearBy) {
        (self.points, self.known.into_inner())
    }

    pub(super) fn again((points, known): (Vec<Point>, NearBy)) -> Places {
        Places { points, known: RefCell::new(known) }
    }

    /// Whether a load or a store of this address may be at one of them. No: it is certain that it isn't.
    pub(super) fn may_have(&self, jvm: &Jvm, process: (u32, u32), at: u64) -> bool {
        if self.points.is_empty() {
            return false;
        }
        let Ok(o) = jvm.object(at as i64) else { return true };
        let wanted = |p: &Point| matches!(p, Point::Place(wanted, _) if wanted.contains('['));
        // One with an address is of that object only.
        let is_of_this = |p: &Point| {
            let Point::Place(wanted, _) = p else { return false };
            wanted.split_once('@').is_some_and(|(_, rest)| {
                let end = rest.find(|c: char| !c.is_ascii_digit()).unwrap_or(rest.len());
                rest[..end].parse::<u64>().map_or(true, |n| n == o.at)
            })
        };
        if self.points.iter().any(is_of_this) {
            return true;
        }
        let from = (at - o.at) as u32;
        let is_static = match o.kind {
            // The name of an element ends with its brackets.
            Kind::Array(_) => return self.points.iter().any(wanted),
            Kind::Raw | Kind::Bytes(_) => return true,
            Kind::Statics => true,
            _ if from < jvm.header() => return true,
            Kind::Instance | Kind::Lambda(_) | Kind::Mirror(_) => false,
        };
        let is_one = || jvm.place(at).is_none_or(|name| self.points.iter().any(|p| p.is_named(Some(jvm), at, &name)));
        *self.known.borrow_mut().entry((process, o.class, is_static, from)).or_insert_with(is_one)
    }
}

/// `java.util.Map` for `java.util.Map` and for `Map`; `java.util.Map$Entry` for `Map$Entry`, for `Map.Entry` as Java's code has it, and
/// for `Entry` too.
pub(super) fn is_class(name: &str, wanted: &str) -> bool {
    // From the end: there most names differ at once.
    let is_end = || name.bytes().rev().zip(wanted.bytes().rev()).all(|(a, b)| a == b || a == b'$' && b == b'.');
    let ends = name.len().checked_sub(wanted.len()).filter(|_| is_end());
    ends.is_some_and(|n| n == 0 || matches!(name.as_bytes()[n - 1], b'.' | b'$'))
}

/// `Class.name(descriptor)`, as the JVM has it, in three parts.
pub(super) fn parted(name: &str) -> (&str, &str, &str) {
    let (before, descriptor) = name.split_at(name.find('(').unwrap_or(name.len()));
    let (class, method) = before.rsplit_once('.').unwrap_or(("", before));
    (class, method, descriptor)
}

/// Where in a method the line begins, each time that it does: a jump back within it isn't another beginning.
pub(super) fn begins(jvm: &Jvm, m: &Method, line: u16) -> Option<Vec<bool>> {
    let on: Vec<bool> = (0..m.code.len()).map(|at| jvm.line(m, at) == Some(line)).collect();
    let begins = |at: usize| on[at] && (at == 0 || !on[at - 1]);
    Some((0..on.len()).map(begins).collect()).filter(|b: &Vec<bool>| b.contains(&true))
}

/// What comes after a word is apart from it.
fn starts_a_word(rest: &str) -> bool {
    rest.is_empty() || rest.starts_with(' ')
}

/// The kinds of step that a place can be named with. The longer first, where one begins another.
const KINDS: [&str; 12] =
    ["try again", "try lock", "changes", "unlock", "notify", "again", "store", "woken", "load", "lock", "swap", "wait"];

/// Words as they are, or in quotes where the text around them would take something from them.
fn quoted(words: &str) -> String {
    let is_plain =
        words == words.trim() && !words.is_empty() && !words.starts_with('"') && !words.contains(char::is_control);
    if is_plain {
        return words.into();
    }
    let mut all = String::from('"');
    for c in words.chars() {
        match c {
            '"' | '\\' => all.extend(['\\', c]),
            '\n' => all.push_str("\\n"),
            '\r' => all.push_str("\\r"),
            '\t' => all.push_str("\\t"),
            c => all.push(c),
        }
    }
    all + "\""
}

/// The other way round. Words that only begin with a quote are as they are.
fn unquoted(words: &str) -> Result<String, String> {
    let Some(within) = words.strip_prefix('"').and_then(|w| w.strip_suffix('"')) else { return Ok(words.into()) };
    let (mut all, mut rest) = (String::new(), within.chars());
    while let Some(c) = rest.next() {
        all.push(match c {
            '\\' => match rest.next() {
                Some('n') => '\n',
                Some('r') => '\r',
                Some('t') => '\t',
                Some(c @ ('"' | '\\')) => c,
                _ => return Err(format!("{words}: expected \\n, \\r, \\t, \\\" or \\\\ after a backslash")),
            },
            '"' => return Err(format!("{words}: a quote within quotes is written \\\"")),
            c => c,
        });
    }
    Ok(all)
}

/// `over from line 12 at depth 3, not in java.*`, what comes after `step`, in the words that [`Point::parse`] takes.
fn step_words(text: &str) -> Option<Vec<String>> {
    let (text, without) = text.split_once(", not in ").unwrap_or((text, ""));
    let (goes, rest) = text.split_once(' ')?;
    let goes = match goes {
        "over" => "next",
        "into" | "out" => goes,
        _ => return None,
    };
    let (line, deep) = rest.strip_prefix("from line ").map_or(Some(("", rest)), |r| r.split_once(' '))?;
    let all = [goes, deep.strip_prefix("at depth ")?, line];
    let without = without.split(',').map(str::trim).filter(|w| !w.is_empty());
    Some(all.into_iter().chain(without).map(String::from).collect())
}

impl std::fmt::Display for StepScope {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str(match self {
            StepScope::Into => "into",
            StepScope::Over => "over",
            StepScope::Out => "out",
        })
    }
}

/// As [`Point::read`] takes it.
impl std::fmt::Display for Point {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        let with = |f: &mut std::fmt::Formatter, word: &str, more: &str| match more {
            "" => write!(f, "{word}"),
            _ => write!(f, "{word} {more}"),
        };
        let number = |n: &Option<u64>| n.map(|n| n.to_string()).unwrap_or_default();
        match self {
            Point::Method(m) => write!(f, "{m}"),
            Point::Line(m, n) => write!(f, "{m}:{n}"),
            Point::Source(file, n) => write!(f, "source {file}:{n}"),
            Point::Instruction(m, at) => write!(f, "{m}@{at}"),
            Point::Place(name, kind) if kind.is_empty() => write!(f, "place {name}"),
            Point::Place(name, kind) => write!(f, "{kind} {name}"),
            Point::Text(t) => write!(f, "text {}", quoted(t)),
            Point::New(class) => write!(f, "new {class}"),
            Point::Begins(name) if name.is_empty() => write!(f, "begins"),
            Point::Begins(name) => write!(f, "begins {}", quoted(name)),
            Point::Thread(step, name) if name.is_empty() => write!(f, "{}", step.word()),
            Point::Thread(step, name) => write!(f, "{} {}", step.word(), quoted(name)),
            Point::Ends => write!(f, "ends"),
            Point::Says(None, t) => write!(f, "outputs {}", quoted(t)),
            Point::Says(Some(m), t) => write!(f, "machine {m} outputs {}", quoted(t)),
            Point::Next { deep, line, goes, without } => {
                write!(f, "step {goes} ")?;
                if let Some(line) = line {
                    write!(f, "from line {line} ")?;
                }
                write!(f, "at depth {deep}")?;
                if without.is_empty() {
                    return Ok(());
                }
                write!(f, ", not in {}", without.join(", "))
            }
            Point::Code((m, p), method, at) => write!(f, "process {m}/{p} method {method}@{at}"),
            Point::Defines(classes) => with(f, "defines", &classes.join(", ")),
            Point::Throws => write!(f, "throws"),
            Point::Returns(m) => write!(f, "returns {m}"),
            Point::CalledFrom(m, caller) => write!(f, "{m} from {caller}"),
            Point::ThrowsOf(class) => write!(f, "throws {class}"),
            Point::Socket { writes, port } => {
                let port = port.map(|p| p.to_string()).unwrap_or_default();
                with(f, if *writes { "writes socket" } else { "reads socket" }, &port)
            }
            Point::ChangesFile(path) if path.is_empty() => write!(f, "changes file"),
            Point::ChangesFile(path) => write!(f, "changes file {}", quoted(path)),
            Point::Blocks(class) if class.is_empty() => write!(f, "blocked"),
            Point::Blocks(class) => write!(f, "blocked on {class}"),
            Point::Allocates(n) => with(f, "allocates memory", &number(n)),
            Point::Frees(n) => with(f, "frees memory", &number(n)),
            Point::UsesMemory(n) => with(f, "uses memory", &number(n)),
            Point::DeadLocal(class) => with(f, "dead local", class),
            Point::Depth(n) => write!(f, "stack depth {n}"),
            Point::AnyLine(without) if without.is_empty() => write!(f, "any line"),
            Point::AnyLine(without) => write!(f, "any line not in {}", without.join(", ")),
            Point::Any => write!(f, "anywhere"),
        }
    }
}

impl Point {
    /// What it is, then its words: `["line", "Main.run", "12"]`, `["place", "Main.x", "store"]`.
    pub fn parse(words: &[&str]) -> Result<Point, String> {
        let number = |n: &str| n.parse::<u16>().map_err(|_| format!("number out of range: {n}"));
        let strings = |all: &[&str]| all.iter().map(|w| w.to_string()).collect();
        Ok(match *words {
            ["method", m] => Point::Method(m.into()),
            ["line", m, n] => Point::Line(m.into(), number(n)?),
            ["source", file, n] => Point::Source(file.into(), number(n)?),
            ["throws"] => Point::Throws,
            ["throws", class] => Point::ThrowsOf(class.into()),
            ["returns", m] => Point::Returns(m.into()),
            ["socket", way @ ("read" | "write"), port] => {
                let port = if port.is_empty() { None } else { Some(number(port)?) };
                Point::Socket { writes: way == "write", port }
            }
            ["blocks"] => Point::Blocks(String::new()),
            ["blocks", class] => Point::Blocks(class.into()),
            ["file", path] => Point::ChangesFile(path.into()),
            ["dead", "local", class] => Point::DeadLocal(class.into()),
            ["stack", "depth", n] => {
                Point::Depth(n.parse().ok().filter(|n| *n > 0).ok_or("stack depth: expected a number of calls")?)
            }
            [does @ ("allocates" | "frees" | "uses"), "memory", n] => {
                let n = if n.is_empty() { Ok(None) } else { n.parse().map(Some) };
                let n = n.map_err(|_| format!("{does} memory: expected a number"))?;
                match does {
                    "allocates" => Point::Allocates(n),
                    "frees" => Point::Frees(n),
                    _ => Point::UsesMemory(n),
                }
            }
            ["method", m, "from", caller] => Point::CalledFrom(m.into(), caller.into()),
            ["instruction", m, at] => Point::Instruction(m.into(), number(at)?),
            ["place", p, kind] if kind.is_empty() || KINDS.contains(&kind) => Point::Place(p.into(), kind.into()),
            ["place", _, kind] => {
                return Err(format!("unknown kind of step: {kind:?}; expected one of {}", KINDS.join(", ")));
            }
            ["new", class] => Point::New(class.into()),
            ["text", t] => Point::Text(t.into()),
            ["begins", name] => Point::Begins(name.into()),
            [word, name] if ThreadStep::of(word).is_some() => {
                Point::Thread(ThreadStep::of(word).expect("just looked at"), name.into())
            }
            ["ends"] => Point::Ends,
            ["says", "", t] => Point::Says(None, t.into()),
            ["says", m, t] => Point::Says(Some(m.parse().map_err(|_| format!("number out of range: {m}"))?), t.into()),
            ["next" | "into" | "out", deep, line, ref without @ ..] => {
                let goes = match words[0] {
                    "next" => StepScope::Over,
                    "into" => StepScope::Into,
                    _ => StepScope::Out,
                };
                let line = if line.is_empty() { None } else { Some(number(line)?) };
                Point::Next { deep: number(deep)? as usize, line, goes, without: strings(without) }
            }
            ["code", process, method, at] => {
                let (m, p) =
                    process.split_once('/').ok_or_else(|| format!("{process}: expected a process, such as 0/1"))?;
                let index = |n: &str| n.parse::<u32>().map_err(|_| format!("number out of range: {n}"));
                Point::Code((index(m)?, index(p)?), index(method)?, number(at)?)
            }
            ["defines", ref classes @ ..] => Point::Defines(strings(classes)),
            ["any", "line", ref without @ ..] => Point::AnyLine(strings(without)),
            ["anywhere"] => Point::Any,
            _ => return Err(format!("invalid point syntax: {words:?}")),
        })
    }

    /// As a person writes it: `Till.pay`, `Till.pay(I)V`, `Till.pay:12` or `Till:12`, `Till.pay@16`, `Pool.close from Till.pay`,
    /// `returns Till.pay`, `throws` or `throws IllegalStateException`, `new Node`, `begins NAME`, `ends`, `parks`, `unparks NAME`,
    /// `interrupts NAME`, `starts NAME`, `outputs WORDS`, `machine 1 outputs WORDS`, `text WORDS`,
    /// `reads socket 7000`, `writes socket`, `changes file /data/`, `blocked`, `blocked on Queue`, or a kind of step and its place:
    /// `store Till.balance`, `try lock Till`, and `place Till.balance` for any kind. Words that begin or end with a space are in quotes,
    /// as in a Java string: `outputs "  ready"`. What [`Point`]'s `Display` writes is read as the same point.
    pub fn read(text: &str) -> Result<Point, String> {
        let words = Point::words_of(text)?;
        Point::parse(&words.iter().map(String::as_str).collect::<Vec<_>>())
    }

    /// An access to a field or an element: `Till.balance`, or only those of a kind: `store Till.balance`.
    pub fn of_place(text: &str) -> Result<Point, String> {
        let (kind, name) = text.trim().rsplit_once(' ').unwrap_or(("", text.trim()));
        Point::parse(&["place", name, kind.trim()])
    }

    /// The same, in the words that [`Point::parse`] takes.
    pub fn words_of(text: &str) -> Result<Vec<String>, String> {
        let words = |all: &[&str]| Ok(all.iter().map(|w| w.to_string()).collect());
        let text = text.trim();
        let after = |word: &str| text.strip_prefix(word)?.strip_prefix(' ').map(str::trim);
        let is_number = |n: &&str| !n.is_empty() && n.bytes().all(|b| b.is_ascii_digit());
        let list = |t: &str| t.split(',').map(|w| w.trim().to_string()).filter(|w| !w.is_empty()).collect::<Vec<_>>();
        if matches!(text, "ends" | "throws" | "blocks" | "anywhere") {
            return words(&[text]);
        }
        for word in std::iter::once("begins").chain(ThreadStep::ALL.iter().map(|(word, _)| *word)) {
            if text == word {
                return words(&[word, ""]);
            }
            if let Some(name) = after(word) {
                return words(&[word, &unquoted(name)?]);
            }
        }
        if text == "blocked" {
            return words(&["blocks"]);
        }
        if let Some(class) = after("blocked").and_then(|t| t.strip_prefix("on")).filter(|p| starts_a_word(p)) {
            return words(&["blocks", class.trim()]);
        }
        for kind in ["new", "returns", "throws", "blocks"] {
            if let Some(name) = after(kind) {
                return words(&[kind, name]);
            }
        }
        if let Some(said) = after("outputs").or_else(|| after("says")) {
            return words(&["says", "", &unquoted(said)?]);
        }
        if let Some((machine, said)) = after("machine").and_then(|t| t.split_once(" outputs ")) {
            return words(&["says", machine.trim(), &unquoted(said.trim())?]);
        }
        if let Some(part) = after("text") {
            return words(&["text", &unquoted(part)?]);
        }
        if let Some((file, n)) = after("source").and_then(|t| t.rsplit_once(':')).filter(|(_, n)| is_number(n)) {
            return words(&["source", file, n]);
        }
        if let Some(place) = after("place") {
            return words(&["place", place, ""]);
        }
        if text == "defines" || after("defines").is_some() {
            return Ok([vec!["defines".to_string()], list(&text["defines".len()..])].concat());
        }
        if let Some(rest) = after("any").and_then(|t| t.strip_prefix("line")).filter(|p| starts_a_word(p)) {
            let without = match rest.trim() {
                "" => vec![],
                rest => list(
                    rest.strip_prefix("not in ")
                        .ok_or_else(|| format!("{text:?}: expected `any line not in` and classes"))?,
                ),
            };
            return Ok([vec!["any".to_string(), "line".to_string()], without].concat());
        }
        if let Some(all) = after("step").and_then(step_words) {
            return Ok(all);
        }
        if let Some((process, (method, at))) =
            after("process").and_then(|t| t.split_once(" method ")).and_then(|(p, t)| Some((p, t.split_once('@')?)))
        {
            return words(&["code", process.trim(), method.trim(), at]);
        }
        if let Some(path) = after("changes").and_then(|t| t.strip_prefix("file")).filter(|p| starts_a_word(p)) {
            return words(&["file", &unquoted(path.trim())?]);
        }
        if let Some(class) = after("dead").and_then(|t| t.strip_prefix("local")).filter(|p| starts_a_word(p)) {
            return words(&["dead", "local", class.trim()]);
        }
        if let Some(n) = after("stack").and_then(|t| t.strip_prefix("depth")).filter(|p| starts_a_word(p)) {
            return words(&["stack", "depth", n.trim()]);
        }
        for does in ["allocates", "frees", "uses"] {
            if let Some(n) = after(does).and_then(|t| t.strip_prefix("memory")).filter(|p| starts_a_word(p)) {
                return words(&[does, "memory", n.trim()]);
            }
        }
        for (said, way) in [("reads", "read"), ("writes", "write")] {
            if let Some(port) = after(said).and_then(|t| t.strip_prefix("socket")).filter(|p| starts_a_word(p)) {
                return words(&["socket", way, port.trim().trim_start_matches(':')]);
            }
            if after(way).is_some_and(|t| t.starts_with("socket")) {
                return Err(format!("{text:?}: expected `{said} socket` with an optional port"));
            }
        }
        let is_name = |n: &str| n.contains('.') && !n.contains(' ');
        if let Some((called, caller)) = text.split_once(" from ").map(|(a, b)| (a.trim(), b.trim())) {
            if is_name(called) && is_name(caller) {
                return words(&["method", called, "from", caller]);
            }
        }
        for kind in KINDS {
            if let Some(place) = after(kind) {
                return words(&["place", place, kind]);
            }
        }
        for kind in ["enter", "call", "invoke", "method"] {
            if let Some(name) = after(kind) {
                if !is_name(name) {
                    return Err(format!(
                        "{text:?}: use the method name alone, with its class, such as \"PrintStream.println\", for the point where a thread enters it"
                    ));
                }
                return Err(format!(
                    "{text:?}: use the method name alone, {name:?}, for the point where a thread enters it"
                ));
            }
        }
        for (mark, kind) in [(':', "line"), ('@', "instruction")] {
            if let Some((place, n)) = text.rsplit_once(mark).filter(|(p, n)| is_number(n) && !p.contains(' ')) {
                return words(&[kind, place, n]);
            }
        }
        if !is_name(text) {
            return Err(format!(
                "{text:?} is not a method, a line or a step, such as Till.pay, Till:12 or store Till.balance"
            ));
        }
        words(&["method", text])
    }

    /// The numbers of the instructions of this method at which it is.
    pub(super) fn within(&self, jvm: &Jvm, method: u32) -> Option<Vec<bool>> {
        let m = &jvm.methods[method as usize];
        let class = told(parted(&m.name).0);
        let class = class.split(" of loader ").next().unwrap_or(&class);
        let is = |wanted: &str| is_method(&m.name, wanted);
        match self {
            Point::Method(wanted) | Point::CalledFrom(wanted, _) if is(wanted) || implements(jvm, m, wanted) => {
                Some((0..m.code.len()).map(|at| at == 0).collect())
            }
            Point::Returns(wanted) if is(wanted) || implements(jvm, m, wanted) => {
                let returns =
                    |i: &Ins| matches!(i, Ins::Return | Ins::ReturnValue | Ins::ReturnCut(_) | Ins::ReturnWide);
                Some(m.code.iter().map(returns).collect()).filter(|b: &Vec<bool>| b.contains(&true))
            }
            Point::Instruction(wanted, at) if is(wanted) => {
                // Several of ours can come of one: the first.
                let first = m.bytecode.iter().position(|b| b == at)?;
                Some((0..m.code.len()).map(|n| n == first).collect())
            }
            Point::Throws | Point::ThrowsOf(_) => {
                Some(m.code.iter().map(|i| *i == Ins::Throw).collect()).filter(|b: &Vec<bool>| b.contains(&true))
            }
            Point::Allocates(_) => {
                let does = |i: &Ins| matches!(i, Ins::Allocate | Ins::Sys(Sys::Map));
                Some(m.code.iter().map(does).collect()).filter(|b: &Vec<bool>| b.contains(&true))
            }
            Point::Frees(_) => {
                let does = |i: &Ins| matches!(i, Ins::Free | Ins::Sys(Sys::Unmap));
                Some(m.code.iter().map(does).collect()).filter(|b: &Vec<bool>| b.contains(&true))
            }
            Point::Line(wanted, line) if is(wanted) || is_class(class, &wanted.replace('/', ".")) => {
                begins(jvm, m, *line)
            }
            Point::AnyLine(without) if !without.iter().any(|w| is_like(&shown(parted(&m.name).0), w)) => {
                let lines: Vec<_> = (0..m.code.len()).map(|at| jvm.line(m, at)).collect();
                let begins = |at: usize| lines[at].is_some() && (at == 0 || lines[at] != lines[at - 1]);
                Some((0..lines.len()).map(begins).collect()).filter(|b: &Vec<bool>| b.contains(&true))
            }
            Point::Source(file, line) if jvm.source(m.class).is_some_and(|s| s == *file) => begins(jvm, m, *line),
            Point::Code(_, of, at) if *of == method => {
                let first = m.bytecode.iter().position(|b| b >= at)?;
                Some((0..m.code.len()).map(|n| n == first).collect())
            }
            _ => None,
        }
    }

    /// What a point asks of a thread that stands at one of its instructions: who called, or what is thrown.
    fn is_meant(&self, jvm: &Jvm, thread: &crate::jvm::Thread) -> bool {
        match self {
            Point::Allocates(n) | Point::Frees(n) => {
                let does = thread.frames.last().map(|f| jvm.methods[f.method as usize].code[f.at as usize]);
                // How far below the top of its operands the size or the address is.
                let below = match does {
                    Some(Ins::Allocate | Ins::Free) => 1,
                    Some(Ins::Sys(s)) if s == Sys::Map => s.operands() - 3,
                    Some(Ins::Sys(s)) => s.operands(),
                    _ => return false,
                };
                let has = thread.slots.len().checked_sub(below).map(|i| thread.slots[i]);
                // To free nothing is allowed, and does nothing.
                has.is_some_and(|has| has != 0 && n.is_none_or(|n| n == has as u64))
            }
            Point::CalledFrom(_, caller) => {
                let from = thread.frames.iter().rev().nth(1);
                from.is_some_and(|f| is_method(&jvm.methods[f.method as usize].name, caller))
            }
            Point::ThrowsOf(wanted) => {
                let Some(thrown) = thread.slots.last().copied().filter(|t| *t != 0) else { return false };
                let own = jvm.class_of(thrown).map(|c| told(&c.name)).unwrap_or_default();
                let wanted = wanted.replace('/', ".");
                std::iter::once(own).chain(jvm.above(thrown as u64)).any(|name| is_class(&name, &wanted))
            }
            _ => true,
        }
    }

    /// Whether a thread's own steps, and then its loads and stores, can come to it only at an instruction that
    /// [`Point::within`] marks, or not at all.
    pub(super) fn is_at_marks(&self) -> (bool, bool) {
        match self {
            Point::Next { .. } | Point::New(_) | Point::DeadLocal(_) | Point::Depth(_) | Point::Any => (false, false),
            Point::Place(..) | Point::Text(_) | Point::UsesMemory(_) => (true, false),
            _ => (true, true),
        }
    }

    /// Whether a step that has to do with this place is one that a [`Point::Place`] means.
    pub(super) fn is_touched(&self, process: &Process, touch: &Touch) -> bool {
        let Point::Place(_, kind) = self else { return false };
        // Whoever enters a monitor tries first, and waits for it only if another has it.
        let enters = kind == "lock" && touch.word == "try lock";
        if !kind.is_empty() && touch.word != kind && !(touch.changes && kind == "changes") && !enters {
            return false;
        }
        self.is_named(process.jvm(), touch.at, &touch.name)
    }

    /// Whether what is at an address, which has this name, is the place of a [`Point::Place`].
    fn is_named(&self, jvm: Option<&Jvm>, at: u64, name: &str) -> bool {
        let Point::Place(wanted, _) = self else { return false };
        // Most aren't, and most of them don't even have its last word.
        if wanted.rsplit(['.', '/']).next().is_some_and(|last| !last.contains('@') && !name.contains(last)) {
            return false;
        }
        // A field is that of the class that declares it, too, or of any between.
        let field = name
            .split_once('@')
            .filter(|f| f.1.split_once('.').is_some_and(|f| wanted.rsplit_once('.').is_some_and(|w| f.1 == w.1)));
        is_place(name, wanted)
            || field
                .zip(jvm)
                .is_some_and(|(f, jvm)| jvm.above(at).any(|class| is_place(&format!("{class}@{}", f.1), wanted)))
    }

    /// Whether the thread stands there now.
    pub(super) fn is_at(&self, world: &World, who: Who, known: &mut Known) -> Result<bool, Stop> {
        let Some(process) = world.machines.get(who.0 as usize).and_then(|m| m.processes.get(who.1 as usize)) else {
            return Ok(false);
        };
        let gone = world.is_gone(who);
        if gone || *self == Point::Ends {
            return Ok(gone && *self == Point::Ends);
        }
        if *self == Point::Any {
            return Ok(true);
        }
        if matches!(self, Point::Code(of, ..) if *of != (who.0, who.1)) {
            return Ok(false);
        }
        if let Point::Method(_)
        | Point::Line(..)
        | Point::Source(..)
        | Point::AnyLine(_)
        | Point::Instruction(..)
        | Point::Code(..)
        | Point::Returns(_)
        | Point::CalledFrom(..)
        | Point::ThrowsOf(_)
        | Point::Allocates(_)
        | Point::Frees(_)
        | Point::Throws = self
        {
            let Some((method, at)) = process.stands_in(who.2) else { return Ok(false) };
            let Program::Jvm(jvm) = &process.program else { return Ok(false) };
            if jvm.methods[method as usize].code.is_empty() {
                return Ok(false);
            }
            let places = known.entry((who.0, who.1, method)).or_insert_with(|| self.within(jvm, method));
            let is_there = places.as_ref().is_some_and(|p| p.get(at as usize) == Some(&true));
            let Some(Body::Jvm(thread)) = process.threads.get(who.2).map(|t| &t.body) else { return Ok(false) };
            // A debugger's: a synchronized method begins once it has its monitor.
            let is_debuggers =
                || matches!(self, Point::Code(..)) || matches!(self, Point::Method(m) if m.ends_with(".*"));
            let has_begun = |f: &crate::jvm::thread::Frame| f.at != 0 || f.is_at_its_beginning();
            if is_there && is_debuggers() && !thread.frames.last().is_some_and(has_begun) {
                return Ok(false);
            }
            return Ok(is_there && self.is_meant(jvm, thread));
        }
        if let Point::Begins(name) = self {
            let new = matches!(process.threads.get(who.2).map(|t| &t.body), Some(Body::Jvm(t)) if !t.has_begun());
            return Ok(new && (name.is_empty() || world.thread_name(who).as_ref() == Some(name)));
        }
        if let Point::Depth(n) = self {
            let (deep, at) = world.position(who);
            return Ok(deep >= *n && at.is_some_and(|(_, at)| at == 0));
        }
        if let Point::DeadLocal(wanted) = self {
            let (Some(jvm), Some((method, at))) = (process.jvm(), process.stands_in(who.2)) else { return Ok(false) };
            // Most instructions are no such place.
            if !jvm.may_be_a_safepoint(method, at) {
                return Ok(false);
            }
            let wanted = wanted.replace('/', ".");
            let is_one = |object: Serial| {
                let Some(at) = jvm.place_of_object(object) else { return false };
                let own = jvm.class_of(at).map(|c| told(&c.name)).unwrap_or_default();
                std::iter::once(own).chain(jvm.above(at as u64)).any(|name| is_class(&name, &wanted))
            };
            return Ok(process.collectible_locals(who.2).iter().any(|i| wanted.is_empty() || is_one(i.object)));
        }
        if let Point::New(wanted) = self {
            let (Some((method, at)), Some(jvm)) = (process.stands_in(who.2), process.jvm()) else { return Ok(false) };
            let Some(Ins::New(c) | Ins::NewArray(c)) = jvm.methods[method as usize].code.get(at as usize) else {
                return Ok(false);
            };
            let made = told(&jvm.classes[*c as usize].name);
            return Ok(is_class(made.split(" of loader ").next().unwrap_or(&made), &wanted.replace('/', ".")));
        }
        if let Point::Next { deep, line, goes, without } = self {
            let calls = process.threads.get(who.2).map(|t| &t.body);
            let (Some(Body::Jvm(thread)), Some(jvm)) = (calls, process.jvm()) else { return Ok(false) };
            let n = thread.frames.len();
            if n > *deep && *goes != StepScope::Into || n >= *deep && *goes == StepScope::Out {
                return Ok(false);
            }
            let Some((method, at)) = process.stands_in(who.2) else { return Ok(false) };
            let method = &jvm.methods[method as usize];
            let now = jvm.line(method, at as usize);
            if !now.is_some_and(|now| *line != Some(now) || n != *deep) {
                return Ok(false);
            }
            let class = shown(parted(&method.name).0);
            return Ok(!without.iter().any(|w| is_like(&class, w)));
        }
        if let Point::Blocks(class) = self {
            // One whose own stores wait goes on when they have gone to memory.
            let blocks = !world.ends_jvm(who) && !world.can_go(who)? && process.memory.waiting(who.2).is_empty();
            return Ok(blocks && (class.is_empty() || process.waits_on_class(who.2, class)));
        }
        if let Point::UsesMemory(at) = self {
            if let (Some(jvm), Some(Body::Jvm(thread))) = (process.jvm(), process.threads.get(who.2).map(|t| &t.body)) {
                let stands = process.stands_in(who.2);
                let ins = stands.and_then(|(m, at)| jvm.methods[m as usize].code.get(at as usize));
                if matches!(ins, Some(Ins::Free)) {
                    return Ok(Point::Frees(*at).is_meant(jvm, thread));
                }
            }
            let Some(r) = world.next_request(who)? else { return Ok(false) };
            return Ok(process.uses_native(who.2, &r, *at));
        }
        if let Point::ChangesFile(path) = self {
            let machine = &world.machines[who.0 as usize];
            // On Windows as `/data` or as `C:\\data`.
            let plain = |p: &str| match machine.disk.system.is_windows() {
                true => p.strip_prefix("C:").unwrap_or(p).replace('\\', "/"),
                false => p.into(),
            };
            let begins = |p: &str| plain(p).starts_with(&plain(path));
            let change = machine.file_change(who.1, who.2)?;
            return Ok(change.is_some_and(|c| begins(&c.path) || c.to.is_some_and(|to| begins(&to))));
        }
        let Some(r) = world.next_request(who)?.filter(|r| *r != Request::Own) else { return Ok(false) };
        Ok(match self {
            Point::Place(..) => Touch::of(process, who.2, &r).is_some_and(|touch| self.is_touched(process, &touch)),
            Point::Text(text) => world.describe(Step::Thread(who.0, who.1, who.2)).contains(text),
            Point::Thread(step, name) => {
                let other = |t: u32| world.thread_name((who.0, who.1, t));
                let of = match (step, &r) {
                    (ThreadStep::Parks, Request::Park(_)) => world.thread_name(who),
                    (ThreadStep::Unparks, Request::Unpark(t)) | (ThreadStep::Interrupts, Request::Interrupt(t)) => {
                        other(*t)
                    }
                    (ThreadStep::Starts, Request::Spawn(object)) => process.thread_object_name(*object),
                    _ => return Ok(false),
                };
                name.is_empty() || of.as_ref() == Some(name)
            }
            Point::Socket { writes, port } => {
                let fd = match (&r, writes) {
                    (Request::Read { fd, .. } | Request::Scatter { fd, .. }, false) => *fd,
                    (Request::Write { fd, .. }, true) => *fd,
                    _ => return Ok(false),
                };
                let machine = &world.machines[who.0 as usize];
                let socket = match process.number(fd).and_then(|n| machine.open.get(&n)).map(|o| &o.thing) {
                    Some(Thing::Socket(s)) => machine.sockets.sockets.get(s),
                    _ => None,
                };
                let is_of = |s: &Socket, port: u16| s.local.port == port || s.remote.is_some_and(|r| r.port == port);
                socket.is_some_and(|s| port.is_none_or(|port| is_of(s, port)))
            }
            _ => false,
        })
    }
}

/// `Class.field` or `Class@16.field`, or `Class@16` itself: whether it is this one of whatever object. An address that is
/// asked for has to be the same.
pub(super) fn is_place(name: &str, wanted: &str) -> bool {
    let wanted = wanted.replace('/', ".");
    // Which loader's it is is asked for only if it's said: `Class of loader 1.field`.
    if let (Some((class, rest)), false) = (name.split_once(" of loader "), wanted.contains(" of loader ")) {
        let from = rest.find(|c: char| !c.is_ascii_digit()).unwrap_or(rest.len());
        return is_place(&format!("{class}{}", &rest[from..]), &wanted);
    }
    let cut = |name: &str| match name.split_once('@') {
        Some((class, rest)) => {
            let from = rest.find(|c: char| !c.is_ascii_digit()).unwrap_or(rest.len());
            format!("{class}{}", &rest[from..])
        }
        None => name.into(),
    };
    // An element of an array is asked for by the array's class.
    if wanted.ends_with("[]") {
        return is_class(name.split('@').next().unwrap_or(name), &wanted);
    }
    is_class(name, &wanted) || !wanted.contains('@') && is_class(&cut(name), &wanted)
}

/// What a step has to do with a place.
pub(super) struct Touch {
    pub(super) word: &'static str,
    at: u64,
    pub(super) name: String,
    changes: bool,
}

impl Touch {
    pub(super) fn of(process: &Process, t: u32, r: &Request) -> Option<Touch> {
        let (word, at) = touched(r)?;
        Some(Touch { word, at, name: process.place(at), changes: changes(process, t, r) })
    }
}

/// Whether the step puts another value into memory than the last that the thread can see there.
fn changes(process: &Process, t: u32, r: &Request) -> bool {
    let (at, size, new) = match r {
        Request::Store { at, size, value, .. } => (*at, *size, *value),
        Request::Swap(s) => (s.at, s.size, s.new),
        _ => return false,
    };
    let was = process.memory.latest_value(t, at, size);
    let is_same = |v: i64| (v ^ was) & mask(size) == 0;
    !is_same(new) && !matches!(r, Request::Swap(s) if !is_same(s.old))
}

fn mask(size: u8) -> i64 {
    if size == 8 {
        -1
    } else {
        (1 << (8 * size)) - 1
    }
}

/// What a step does to which address, in the words of [`World::describe`].
pub(super) fn touched(r: &Request) -> Option<(&'static str, u64)> {
    Some(match r {
        Request::Load { at, .. } => ("load", *at),
        Request::Store { at, .. } => ("store", *at),
        Request::Swap(Swap { at, .. }) => ("swap", *at),
        Request::Lock(at) => ("lock", *at),
        Request::TryLock(at, _) => ("try lock", *at),
        Request::Unlock(at, _) => ("unlock", *at),
        Request::Wait { at, .. } => ("wait", *at),
        Request::Woken { at, .. } => ("woken", *at),
        Request::Again(at) => ("again", *at),
        Request::TryAgain { at, .. } => ("try again", *at),
        Request::Notify { at, .. } => ("notify", *at),
        _ => return None,
    })
}

/// Whether a method is one of this name, as in `Main.run` or `Main.run(I)V`, whichever loader its class has.
pub(super) fn is_method(method: &str, wanted: &str) -> bool {
    let (class, name, descriptor) = parted(method);
    let class = told(class);
    let (c, n, d) = parted(wanted);
    let class = class.split(" of loader ").next().unwrap_or(&class);
    let wanted = c.replace('/', ".");
    // A debugger's: every method of the classes with such names.
    if n == "*" {
        return is_like(class, &wanted);
    }
    is_class(class, &wanted) && n == name && (d.is_empty() || d == descriptor)
}

impl Process {
    /// The method and instruction that a thread of a JVM is about to do; none if it is between two.
    pub(super) fn stands_in(&self, t: u32) -> Option<(u32, u32)> {
        match self.threads.get(t).filter(|t| !t.gone).map(|t| &t.body) {
            Some(Body::Jvm(b)) if b.has_begun() && b.first.is_none() => b.frames.last().map(|f| (f.method, f.at)),
            _ => None,
        }
    }

    /// The same for the access that the thread does next, also if it is a part of an instruction: a half of a long on 32 bits, or an
    /// element of a vector. A point is reached once for the whole instruction, so `stands_in` has none of them.
    pub(super) fn accesses_in(&self, t: u32) -> Option<(u32, u32)> {
        self.stands_in(t).or_else(|| match self.threads.get(t).map(|t| &t.body) {
            Some(Body::Jvm(b))
                if matches!(b.first, Some(First::Halves(_) | First::Vector(_) | First::Stores { .. })) =>
            {
                b.frames.last().map(|f| (f.method, f.at))
            }
            _ => None,
        })
    }

    /// Whether what the thread waits for is a monitor or a lock of this class, or of one within it.
    fn waits_on_class(&self, t: u32, wanted: &str) -> bool {
        let on = self.threads_waits().into_iter().find(|w| w.0 == t && w.2 != 0).map(|w| self.place(w.2 as u64));
        on.is_some_and(|on| {
            let class = on.split(['@', ' ']).next().unwrap_or(&on);
            let ends = class.match_indices('$').map(|(at, _)| at).chain([class.len()]);
            let wanted = wanted.replace('/', ".");
            ends.into_iter().any(|end| is_class(&class[..end], &wanted))
        })
    }

    pub(crate) fn jvm(&self) -> Option<&Jvm> {
        match &self.program {
            Program::Jvm(j) => Some(j),
            Program::Toy(_) | Program::Scripted(_) => None,
        }
    }
}

impl World {
    /// The methods of this name, as in `Main.run` or `Main.run(I)V`: their numbers and whole names. Of one whose class isn't
    /// there yet, nothing.
    pub fn methods_named(&self, (m, p): (u32, u32), name: &str) -> Vec<(u32, String)> {
        let Some(jvm) = self.jvm(m, p) else { return vec![] };
        let is = |id: &u32| !jvm.compiled.contains_key(id) && is_method(&jvm.methods[*id as usize].name, name);
        let ids = (0..jvm.methods.len() as u32).filter(|id| jvm.methods[*id as usize].member.is_some());
        ids.filter(is).map(|id| (id, jvm.methods[id as usize].name.to_string())).collect()
    }

    /// The first of the points that the thread stands at now.
    pub fn is_at(&self, who: Who, points: &[Point]) -> Result<Option<usize>, Stop> {
        for (i, p) in points.iter().enumerate() {
            if p.is_at(self, who, &mut Known::new())? {
                return Ok(Some(i));
            }
        }
        Ok(None)
    }

    /// How many calls deep a thread is, and in the innermost its method and instruction; that is none between two.
    pub(super) fn position(&self, who: Who) -> (usize, Option<(u32, u32)>) {
        let Some(process) = self.process_of((who.0, who.1)) else { return (0, None) };
        let deep = match process.threads.get(who.2).map(|t| &t.body) {
            Some(Body::Jvm(t)) => t.frames.len(),
            _ => 0,
        };
        (deep, process.stands_in(who.2))
    }
}

/// Whether a method is what comes of a call of the wanted one, which has no code itself.
pub(super) fn implements(jvm: &Jvm, m: &Method, wanted: &str) -> bool {
    let (_, name, descriptor) = parted(&m.name);
    name == parted(wanted).1
        && jvm.methods.iter().any(|w| {
            let (_, n, d) = parted(&w.name);
            let is_it = w.flags & ABSTRACT != 0 && n == name && d == descriptor && is_method(&w.name, wanted);
            is_it && jvm.is_a(m.class, w.class)
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Every kind has its number here, so that a new one doesn't get by.
    fn kind(point: &Point) -> usize {
        match point {
            Point::Method(_) => 0,
            Point::Line(..) => 1,
            Point::Source(..) => 2,
            Point::Instruction(..) => 3,
            Point::Place(..) => 4,
            Point::Text(_) => 5,
            Point::New(_) => 6,
            Point::Begins(_) => 7,
            Point::Ends => 8,
            Point::Says(..) => 9,
            Point::Next { .. } => 10,
            Point::Code(..) => 11,
            Point::Defines(_) => 12,
            Point::Throws => 13,
            Point::Returns(_) => 14,
            Point::CalledFrom(..) => 15,
            Point::ThrowsOf(_) => 16,
            Point::Socket { .. } => 17,
            Point::ChangesFile(_) => 18,
            Point::Blocks(_) => 19,
            Point::Allocates(_) => 20,
            Point::Frees(_) => 21,
            Point::DeadLocal(_) => 22,
            Point::Depth(_) => 23,
            Point::UsesMemory(_) => 24,
            Point::AnyLine(_) => 25,
            Point::Any => 26,
            Point::Thread(..) => 27,
        }
    }

    #[test]
    fn what_a_point_writes_is_read_as_the_same_point() {
        let s = |t: &str| t.to_string();
        let mut all = vec![
            Point::Method(s("com.acme.Till.pay(I[Ljava/lang/String;)V")),
            Point::Method(s("Node.<init>")),
            Point::Line(s("Till.pay"), 65535),
            Point::Source(s("com/acme/Till.java"), 12),
            Point::Instruction(s("Till.pay"), 0),
            Point::New(s("Node[]")),
            Point::Ends,
            Point::Code((1, 2), 70_000, 16),
            Point::Throws,
            Point::Returns(s("Till.pay")),
            Point::CalledFrom(s("Pool.close"), s("Till.pay")),
            Point::ThrowsOf(s("IllegalStateException")),
            Point::Depth(500),
            Point::Any,
        ];
        all.extend(KINDS.into_iter().chain([""]).map(|k| Point::Place(s("Till.balance"), s(k))));
        let words = [
            "ready",
            "outputs from a b",
            " two  words ",
            "\"quoted\"",
            "\"",
            "a\nb\\n\t\"",
            "4",
            "on x",
            "",
            "any line",
        ];
        for t in words.map(s) {
            all.extend(ThreadStep::ALL.map(|(_, step)| Point::Thread(step, t.clone())));
            let more = [Point::Text(t.clone()), Point::Begins(t.clone()), Point::ChangesFile(t.clone())];
            all.extend(more.into_iter().chain([Point::Says(None, t.clone()), Point::Says(Some(70_000), t)]));
        }
        for class in ["", "Till"].map(s) {
            all.extend([Point::Blocks(class.clone()), Point::DeadLocal(class)]);
        }
        for n in [None, Some(0), Some(u64::MAX)] {
            all.extend([Point::Allocates(n), Point::Frees(n), Point::UsesMemory(n)]);
        }
        for port in [None, Some(7000)] {
            all.extend([true, false].map(|writes| Point::Socket { writes, port }));
        }
        for classes in [vec![], vec![s("java.*")], vec![s("java.*"), s("*.Main")]] {
            all.extend([Point::Defines(classes.clone()), Point::AnyLine(classes.clone())]);
            for goes in [StepScope::Into, StepScope::Over, StepScope::Out] {
                let next = |line| Point::Next { deep: 3, line, goes, without: classes.clone() };
                all.extend([next(None), next(Some(12))]);
            }
        }
        for point in &all {
            assert_eq!(Point::read(&point.to_string()).as_ref(), Ok(point), "{point}");
        }
        let kinds: std::collections::BTreeSet<usize> = all.iter().map(kind).collect();
        assert!(kinds.into_iter().eq(0..28));
        assert_eq!(Point::Says(Some(1), s(" a")).to_string(), "machine 1 outputs \" a\"");
        let next =
            Point::Next { deep: 3, line: Some(12), goes: StepScope::Over, without: vec![s("java.*"), s("sun.*")] };
        assert_eq!(next.to_string(), "step over from line 12 at depth 3, not in java.*, sun.*");
        for wrong in ["outputs \"a\" b\"", "text \"\\x\"", "any line in Till", "process 0 method 1@2", "step over at 3"]
        {
            assert!(Point::read(wrong).is_err(), "{wrong}");
        }
    }

    #[test]
    fn a_point_is_read_as_a_person_writes_it() {
        assert_eq!(Point::of_place("store Till.balance"), Point::read("store Till.balance"));
        assert_eq!(Point::of_place("Till.balance"), Point::read("place Till.balance"));
        assert!(Point::of_place("stores Till.balance").is_err_and(|e| e.contains("unknown kind of step: \"stores\"")));
        let place = |p: &str, kind: &str| Point::Place(p.into(), kind.into());
        for (text, point) in [
            ("Till.pay", Point::Method("Till.pay".into())),
            ("Till.pay(I)V", Point::Method("Till.pay(I)V".into())),
            ("Till.pay:12", Point::Line("Till.pay".into(), 12)),
            ("Till:12", Point::Line("Till".into(), 12)),
            ("Till.pay@16", Point::Instruction("Till.pay".into(), 16)),
            ("Pool.close from Till.pay", Point::CalledFrom("Pool.close".into(), "Till.pay".into())),
            ("returns Till.pay", Point::Returns("Till.pay".into())),
            ("throws", Point::Throws),
            ("throws IllegalStateException", Point::ThrowsOf("IllegalStateException".into())),
            ("new Node[]", Point::New("Node[]".into())),
            ("begins", Point::Begins("".into())),
            ("begins pool-1 worker", Point::Begins("pool-1 worker".into())),
            ("ends", Point::Ends),
            ("parks", Point::Thread(ThreadStep::Parks, "".into())),
            ("unparks pool-1 worker", Point::Thread(ThreadStep::Unparks, "pool-1 worker".into())),
            ("starts \" x\"", Point::Thread(ThreadStep::Starts, " x".into())),
            ("says all paid", Point::Says(None, "all paid".into())),
            ("reads socket", Point::Socket { writes: false, port: None }),
            ("writes socket 7000", Point::Socket { writes: true, port: Some(7000) }),
            ("changes Till.balance", place("Till.balance", "changes")),
            ("blocks", Point::Blocks("".into())),
            ("blocked", Point::Blocks("".into())),
            ("blocked on Till", Point::Blocks("Till".into())),
            ("blocks Till", Point::Blocks("Till".into())),
            ("changes file /data/", Point::ChangesFile("/data/".into())),
            ("allocates memory", Point::Allocates(None)),
            ("allocates memory 1024", Point::Allocates(Some(1024))),
            ("frees memory 455248", Point::Frees(Some(455248))),
            ("dead local Page", Point::DeadLocal("Page".into())),
            ("stack depth 500", Point::Depth(500)),
            ("uses memory 455248", Point::UsesMemory(Some(455248))),
            ("store Till.balance", place("Till.balance", "store")),
            ("try lock Till", place("Till", "try lock")),
            ("lock Till", place("Till", "lock")),
        ] {
            assert_eq!(Point::read(text), Ok(point), "{text}");
        }
        for text in [
            "",
            "Till",
            "call Till.pay",
            "writes socket 70000",
            "write socket",
            "Till.pay:99999",
            "stack depth",
            "stack depth x",
        ] {
            assert!(Point::read(text).is_err(), "{text}");
        }
        // A kind that no step has would never be found.
        assert!(Point::parse(&["place", "Till.balance", "stores"]).is_err());
    }

    #[test]
    fn a_class_is_known_with_its_package_or_without() {
        for wanted in ["java.util.Map$Entry", "Map$Entry", "Entry", "java.util.Map.Entry", "Map.Entry"] {
            assert!(is_class("java.util.Map$Entry", wanted), "{wanted}");
        }
        assert!(!is_class("java.util.HashMap", "Map") && !is_class("java.util.Map", "java$util$Map"));
        assert!(is_place("a.Map$Node@24.next", "Map.Node.next") && is_method("a/Map$Node.next()V", "a.Map.Node.next"));
        assert!(is_place("a.Node@24.next", "Node.next") && is_place("a.Node@24.next", "Node@24.next"));
        for name in ["a.Node of loader 1.next", "a.Node of loader 1@24.next"] {
            assert!(is_place(name, "Node.next") && !is_place(name, "Node of loader 2.next"));
        }
        assert!(is_place("a.Node of loader 1.next", "Node of loader 1.next"));
        assert!(is_place("a.Node[]@24[3]", "Node[]") && !is_place("a.Node[]@24[3]", "Node"));
        assert!(!is_place("a.Node@24.next", "Node@32.next") && !is_place("a.Node@24.next", "next.next"));
    }
}
