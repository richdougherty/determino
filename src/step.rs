//! The things that can happen in a world, and how each is written: `0/0/1`, `drain 0/0/1`.

use crate::disk::system::error_named;
use crate::disk::BackgroundOp;
use crate::jvm::heap::Serial;
use crate::jvm::intrinsics::{Intrinsic, Way};

/// One thing that can happen.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum Step {
    /// What a thread stands before is done: machine, process, thread.
    Thread(u32, u32, u32),
    /// The load that a thread stands before is done, and sees a value so many stores older than the last; or in another way
    /// that differs in what can come after it. On ARM also a compare and swap: one that finds an older value fails.
    Older(u32, u32, u32, u32),
    /// The thread's oldest waiting store reaches memory.
    Drain(u32, u32, u32),
    /// The thread goes on without the load or the store that it stands before, as ARM's processors do: that is done later.
    Later(u32, u32, u32),
    /// What the thread put off as this number, counted from 0, is done; in this one of the ways that a load has.
    Late(u32, u32, u32, u32, u32),
    /// On POWER: a store or a barrier that has gone out reaches one more thread: machine, process, its number, thread.
    Reach(u32, u32, u64, u32),
    /// The packet of this number arrives.
    Deliver(u32),
    /// The packet is lost.
    Lose(u32),
    /// It arrives, and will once more: machines' networks can do that.
    Twice(u32),
    /// It arrives damaged: its checksum is wrong. Only a datagram, and to Linux.
    Damage(u32),
    /// Of what a machine's socket has sent, the next arrives at the other end: so many bytes, or with 0 all that there is
    /// and what stands behind it. Or its request for a connection does, and the answer to that.
    Arrive(u32, u32, u32),
    /// The other end's reset arrives at this machine's socket. What was sent before and hasn't arrived never does.
    Reset(u32, u32),
    /// The machine's kernel has sent the socket's bytes, or its request, for long enough without an answer.
    GiveUp(u32, u32),
    /// Nothing gets from the one machine to the other any more, or it does again.
    Cut(u32, u32),
    Mend(u32, u32),
    /// What the one machine sends to the other takes so many nanoseconds from now on, at the least. What is on its way isn't
    /// changed.
    Latency(u32, u32, u64),
    /// The link from the first machine to the second carries so many bytes in a second. 0: no limit.
    Bandwidth(u32, u32, u64),
    /// Something that the machine's disk does by itself.
    Disk(u32, BackgroundOp),
    /// All stores of the machine's threads are in memory, and all its threads have seen them.
    Settle(u32),
    /// A process's garbage collector: machine, process, and whether it lets go of what only soft references lead to. Only of
    /// a JVM that is set to have such ones ([`crate::jvm::collect::Collects`]).
    Collect(u32, u32, bool),
    /// The next collection leaves this object, and all that it leads to, though nobody may be able to reach it: machine,
    /// process, which object. See [`crate::jvm::collect::GcPlan`].
    Keep(u32, u32, Serial),
    /// This reference comes first on the list of the next collection, after those that were named so before.
    First(u32, u32, Serial),
    /// A thread lets go of an object in a local that nothing reads any more: machine, process, thread, frame, local. See
    /// [`crate::jvm::collect::DeadLocal`].
    Forget(u32, u32, u32, u32, u32),
    /// What a thread stands before fails: a call as if the stack ended there, a new object as if the heap were full, the
    /// start of a thread as if the system had no more. Only the first and the last throw at once: for the second the
    /// thread first looks for room.
    Fail(u32, u32, u32),
    /// The thread throws an exception from where it stands, in place of what it stands before: machine, process, thread, and
    /// the class with its message.
    Throw(u32, u32, u32, Thrown),
    /// The system call that a thread stands before fails with this error, and has done nothing: machine, process, thread.
    /// See [`crate::os::faults`].
    Refused(u32, u32, u32, crate::disk::Error),
    /// The read or write that a thread stands before does so many bytes at the most: machine, process, thread, bytes.
    Short(u32, u32, u32, u32),
    /// The system call that a thread stands before takes so many nanoseconds, and does its work at the end of them: machine,
    /// process, thread, nanoseconds. 0: no longer. See [`crate::os::faults`].
    Delay(u32, u32, u32, u64),
    /// A thread's timed park or wait is over a little before its time, as on Windows, whose own clock for that goes in
    /// large steps: machine, process, thread. Then the thread's own step can come.
    Early(u32, u32, u32),
    /// A thread's park or wait on a monitor is over for no reason, as Java allows: machine, process, thread. Then the thread's
    /// own step can come.
    Wake(u32, u32, u32),
    /// On Linux a thread that closes a listener has done half of it: machine, process, thread. A connection that is made from
    /// now on until the thread's own step is ended at once, before it is reset as all are that nobody accepted.
    Shut(u32, u32, u32),
    /// On Linux a thread does the next so many bytes of the read or write of a file that it stands before, and is still in
    /// the middle of it: machine, process, thread, bytes. See [`crate::os::partial_io`].
    Partly(u32, u32, u32, u32),
    /// A thread notifies one that wakes by itself at the same moment and overlooks that: machine, process, the thread that
    /// notifies. Only of JDK 21, against what Java promises: see [`crate::os::Machine::may_be_overlooked`].
    Overlook(u32, u32, u32),
    /// On a machine of 32 bits: of the two halves of a long that a thread stands before, the high one comes first.
    High(u32, u32, u32),
    /// Of the elements that a thread's vector instruction still has to load or store, this one is next: machine, process,
    /// thread, which (0 is the first of the vector).
    Element(u32, u32, u32, u32),
    /// A JVM's compiler makes code of a method: machine, process, method, the instruction that it begins with (0, or
    /// where a loop begins), and what it chooses. See [`crate::compiler`].
    Compile(u32, u32, u32, u32, u64),
    /// The JVM's quick compiler does, which leaves nothing open: machine, process, method, instruction.
    Quick(u32, u32, u32, u32),
    /// That code is thrown away: machine, process, method.
    Discard(u32, u32, u32),
    /// The thread stands where a loop begins that was compiled, and goes over to that code.
    Over(u32, u32, u32),
    /// From the next call on a JVM does the method of one of HotSpot's intrinsics in this way; none: those of all. Machine,
    /// process, which, way. See [`crate::jvm::intrinsics`].
    Intrinsic(u32, u32, Option<Intrinsic>, Way),
    /// From now on each load and store of a process happens at once and for all its threads, or again as its processor does
    /// them: machine, process. All stores are in memory then, and seen, as after [`Step::Settle`].
    InOrder(u32, u32, bool),
    /// The machine's power fails, and it starts again.
    Power(u32),
    /// A process is made to end at once: machine, process. What it had open is closed, and its locks are let go.
    Kill(u32, u32),
    /// A process gets a signal: machine, process, its number.
    Signal(u32, u32, u32),
    /// So many cycles go by on the machine.
    Tick(u32, u64),
    /// The machine's wall clock is put forward by so many nanoseconds, or back.
    Set(u32, i64),
    /// The machine's disk is full but for so many pages of 4096 bytes, or, below 0, has room without end again. On Linux.
    DiskSpace(u32, i64),
    /// From now on each call of the machine's programs that waits for its drive takes so many nanoseconds.
    DiskLatency(u32, u64),
    /// From now on its drive writes so many bytes in a second for such calls. 0: as many as there are.
    DiskBandwidth(u32, u64),
    /// From now on the machine lets its programs have so many processors, as when a container's limit is changed.
    Processors(u32, u32),
    /// From now on each process of the machine may have so many files and sockets open; below 0: as many as at first.
    OpenFiles(u32, i64),
    /// From now on this is done about the memory outside the heap of the machine's JVMs: the sum of 1, after a wrong access
    /// or free the run goes on; 2, freed addresses are given out again; 4, reading what was never written is an error.
    NativeMemory(u32, u32),
    /// The next time that a page of a file is brought to the machine's drive, it can't write it: machine, file, page. On
    /// ext4. The next who syncs the file is told of it, and the kernel doesn't try again.
    Refuse(u32, u32, u32),
    /// The machine's kernel lets go of a page that its drive has refused, so that programs read what is on the drive: machine, file,
    /// page. On ext4.
    Evict(u32, u32, u32),
    /// The drive has written a page of a file from one byte to another, and not the rest yet: machine, file, page, from,
    /// to. On ext4, in whole sectors of 512 bytes, of a page that was on the disk before.
    Tear(u32, u32, u32, u32, u32),
    /// One bit of a byte of a file is another on the machine's drive, though nobody wrote it: machine, file, byte, bit
    /// (0 to 7). Whoever reads the byte from now on gets it so, and it outlasts the power. Only of a page that doesn't
    /// wait to be written, on ext4 or a disk that is sure. See [`crate::disk::Disk::rot`].
    Rot(u32, u32, u32, u32),
}

/// An exception as `java.io.IOException: the message`, or its class alone. A step is copied often, so each text is kept once for
/// as long as the program runs.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub struct Thrown(&'static str);

impl Thrown {
    pub fn new(text: &str) -> Thrown {
        static KNOWN: std::sync::Mutex<std::collections::BTreeSet<&'static str>> =
            std::sync::Mutex::new(std::collections::BTreeSet::new());
        let mut known = KNOWN.lock().unwrap_or_else(|e| e.into_inner());
        Thrown(known.get(text).copied().unwrap_or_else(|| {
            let kept = &*Box::leak(text.to_string().into_boxed_str());
            known.insert(kept);
            kept
        }))
    }

    /// The class with slashes, and the message if there is one.
    pub fn parts(self) -> (String, Option<String>) {
        let (class, message) = self.0.split_once(": ").map_or((self.0, None), |(c, m)| (c, Some(m.to_string())));
        (class.trim().replace('.', "/"), message)
    }
}

impl Step {
    /// The thread that does what it stands before, if this is such a step.
    pub fn thread(&self) -> Option<(u32, u32, u32)> {
        match *self {
            Step::Thread(m, p, t)
            | Step::Older(m, p, t, _)
            | Step::Later(m, p, t)
            | Step::Partly(m, p, t, _)
            | Step::Refused(m, p, t, _)
            | Step::Short(m, p, t, _)
            | Step::Delay(m, p, t, _)
            | Step::High(m, p, t)
            | Step::Element(m, p, t, _)
            | Step::Overlook(m, p, t)
            | Step::Throw(m, p, t, _)
            | Step::Fail(m, p, t) => Some((m, p, t)),
            _ => None,
        }
    }
}

impl std::fmt::Display for Step {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        match self {
            Step::Thread(m, p, t) => write!(f, "{m}/{p}/{t}"),
            Step::Older(m, p, t, n) => write!(f, "older {m}/{p}/{t}/{n}"),
            Step::Drain(m, p, t) => write!(f, "drain {m}/{p}/{t}"),
            Step::Later(m, p, t) => write!(f, "later {m}/{p}/{t}"),
            Step::Late(m, p, t, n, way) => write!(f, "late {m}/{p}/{t}/{n}/{way}"),
            Step::Reach(m, p, n, t) => write!(f, "reach {m}/{p}/{n}/{t}"),
            Step::Deliver(n) => write!(f, "deliver {n}"),
            Step::Lose(n) => write!(f, "lose {n}"),
            Step::Twice(n) => write!(f, "twice {n}"),
            Step::Damage(n) => write!(f, "damage {n}"),
            Step::Arrive(m, s, n) => write!(f, "arrive {m}/{s}/{n}"),
            Step::Reset(m, s) => write!(f, "reset {m}/{s}"),
            Step::GiveUp(m, s) => write!(f, "give-up {m}/{s}"),
            Step::Cut(from, to) => write!(f, "cut {from}/{to}"),
            Step::Mend(from, to) => write!(f, "mend {from}/{to}"),
            Step::Latency(from, to, n) => write!(f, "latency {from}/{to}/{n}"),
            Step::Bandwidth(from, to, n) => write!(f, "bandwidth {from}/{to}/{n}"),
            Step::Disk(m, BackgroundOp::Send(n)) => write!(f, "send {m}/{n}"),
            Step::Disk(m, BackgroundOp::Page(n, p)) => write!(f, "page {m}/{n}/{p}"),
            Step::Disk(m, BackgroundOp::Commit) => write!(f, "commit {m}"),
            Step::Disk(m, BackgroundOp::Written(n)) => write!(f, "written {m}/{n}"),
            Step::Settle(m) => write!(f, "settle {m}"),
            Step::Collect(m, p, false) => write!(f, "collect {m}/{p}"),
            Step::Collect(m, p, true) => write!(f, "collect {m}/{p}/soft"),
            Step::Keep(m, p, n) => write!(f, "keep {m}/{p}/{n}"),
            Step::First(m, p, n) => write!(f, "first {m}/{p}/{n}"),
            Step::Forget(m, p, t, frame, local) => write!(f, "forget {m}/{p}/{t}/{frame}/{local}"),
            Step::Fail(m, p, t) => write!(f, "fail {m}/{p}/{t}"),
            Step::Throw(m, p, t, thrown) => write!(f, "throw {m}/{p}/{t}/{}", thrown.0),
            Step::Refused(m, p, t, error) => write!(f, "fail {m}/{p}/{t}/{error}"),
            Step::Short(m, p, t, n) => write!(f, "short {m}/{p}/{t}/{n}"),
            Step::Delay(m, p, t, n) => write!(f, "delay {m}/{p}/{t}/{n}"),
            Step::Early(m, p, t) => write!(f, "early {m}/{p}/{t}"),
            Step::Wake(m, p, t) => write!(f, "wake {m}/{p}/{t}"),
            Step::Shut(m, p, t) => write!(f, "shut {m}/{p}/{t}"),
            Step::Partly(m, p, t, n) => write!(f, "partly {m}/{p}/{t}/{n}"),
            Step::Overlook(m, p, t) => write!(f, "overlook {m}/{p}/{t}"),
            Step::High(m, p, t) => write!(f, "high {m}/{p}/{t}"),
            Step::Element(m, p, t, n) => write!(f, "element {m}/{p}/{t}/{n}"),
            Step::Compile(m, p, method, at, n) => write!(f, "compile {m}/{p}/{method}/{at}/{n}"),
            Step::Quick(m, p, method, at) => write!(f, "quick {m}/{p}/{method}/{at}"),
            Step::Discard(m, p, method) => write!(f, "discard {m}/{p}/{method}"),
            Step::Over(m, p, t) => write!(f, "over {m}/{p}/{t}"),
            Step::InOrder(m, p, on) => write!(f, "order {m}/{p}/{}", if *on { "plain" } else { "own" }),
            Step::Intrinsic(m, p, which, way) => {
                write!(f, "intrinsic {m}/{p}/{}/{}", which.map_or("all", Intrinsic::name), way.name())
            }
            Step::Power(m) => write!(f, "power {m}"),
            Step::Kill(m, p) => write!(f, "kill {m}/{p}"),
            Step::Signal(m, p, n) => write!(f, "signal {m}/{p}/{n}"),
            Step::Tick(m, n) => write!(f, "tick {m}/{n}"),
            Step::Set(m, n) => write!(f, "set {m}/{n}"),
            Step::DiskSpace(m, n) => write!(f, "disk-space {m}/{n}"),
            Step::DiskLatency(m, n) => write!(f, "disk-latency {m}/{n}"),
            Step::DiskBandwidth(m, n) => write!(f, "disk-bandwidth {m}/{n}"),
            Step::Processors(m, n) => write!(f, "processors {m}/{n}"),
            Step::OpenFiles(m, n) => write!(f, "open-files {m}/{n}"),
            Step::NativeMemory(m, n) => write!(f, "native-memory {m}/{n}"),
            Step::Refuse(m, n, p) => write!(f, "refuse {m}/{n}/{p}"),
            Step::Evict(m, n, p) => write!(f, "evict {m}/{n}/{p}"),
            Step::Tear(m, n, p, from, to) => write!(f, "tear {m}/{n}/{p}/{from}/{to}"),
            Step::Rot(m, n, at, bit) => write!(f, "rot {m}/{n}/{at}/{bit}"),
        }
    }
}

impl std::str::FromStr for Step {
    type Err = String;
    fn from_str(s: &str) -> Result<Step, String> {
        let (word, rest) = s.trim().split_once(' ').unwrap_or(("", s.trim()));
        let long = || rest.split_once('/').and_then(|(m, n)| Some((m.parse().ok()?, n.parse::<u64>().ok()?)));
        match (word, long()) {
            ("tick", Some((m, n))) => return Ok(Step::Tick(m, n)),
            ("disk-latency", Some((m, n))) => return Ok(Step::DiskLatency(m, n)),
            ("disk-bandwidth", Some((m, n))) => return Ok(Step::DiskBandwidth(m, n)),
            _ => {}
        }
        let time = || rest.split_once('/').and_then(|(m, n)| Some((m.parse().ok()?, n.parse::<i64>().ok()?)));
        match (word, time()) {
            ("set", Some((m, n))) => return Ok(Step::Set(m, n)),
            ("disk-space", Some((m, n))) => return Ok(Step::DiskSpace(m, n)),
            ("open-files", Some((m, n))) => return Ok(Step::OpenFiles(m, n)),
            _ => {}
        }
        if let ("collect", Some(rest)) = (word, rest.strip_suffix("/soft")) {
            if let Some((Ok(m), Ok(p))) = rest.split_once('/').map(|(m, p)| (m.parse(), p.parse())) {
                return Ok(Step::Collect(m, p, true));
            }
        }
        if let ("order", [m, p, which @ ("plain" | "own")]) = (word, &*rest.split('/').collect::<Vec<_>>()) {
            if let (Ok(m), Ok(p)) = (m.parse(), p.parse()) {
                return Ok(Step::InOrder(m, p, *which == "plain"));
            }
        }
        if let ("fail", [m, p, t, error]) = (word, &*rest.split('/').collect::<Vec<_>>()) {
            let known = error_named(error).ok_or_else(|| format!("there is no error {error:?}, as in \"EIO\""))?;
            if let (Ok(m), Ok(p), Ok(t)) = (m.parse(), p.parse(), t.parse()) {
                return Ok(Step::Refused(m, p, t, known));
            }
        }
        if let ("throw", [m, p, t, thrown]) = (word, &*rest.splitn(4, '/').collect::<Vec<_>>()) {
            if let (Ok(m), Ok(p), Ok(t)) = (m.parse(), p.parse(), t.parse()) {
                return Ok(Step::Throw(m, p, t, Thrown::new(thrown)));
            }
        }
        if let ("intrinsic", [m, p, name, way]) = (word, &*rest.split('/').collect::<Vec<_>>()) {
            if let (Ok(m), Ok(p)) = (m.parse(), p.parse()) {
                let which = if *name == "all" { None } else { Some(Intrinsic::named(name)?) };
                let way = Way::named(way)?;
                if let Some(i) = which.filter(|i| !i.has(way)) {
                    return Err(format!("{} can't be {}, but element or off", i.name(), way.name()));
                }
                return Ok(Step::Intrinsic(m, p, which, way));
            }
        }
        if let ("latency" | "bandwidth", Some((link, n))) = (word, rest.rsplit_once('/')) {
            if let (Some((Ok(from), Ok(to))), Ok(n)) =
                (link.split_once('/').map(|(a, b)| (a.parse(), b.parse())), n.parse())
            {
                return Ok(if word == "latency" { Step::Latency(from, to, n) } else { Step::Bandwidth(from, to, n) });
            }
        }
        if let ("delay", Some((thread, n))) = (word, rest.rsplit_once('/')) {
            let of: Result<Vec<u32>, _> = thread.split('/').map(|n| n.parse()).collect();
            if let (Ok([m, p, t]), Ok(n)) = (of.as_deref(), n.parse()) {
                return Ok(Step::Delay(*m, *p, *t, n));
            }
        }
        if let ("compile", Some((rest, n))) = (word, rest.rsplit_once('/')) {
            let of: Result<Vec<u32>, _> = rest.split('/').map(|n| n.parse()).collect();
            if let (Ok([m, p, method, at]), Ok(n)) = (of.as_deref(), n.parse()) {
                return Ok(Step::Compile(*m, *p, *method, *at, n));
            }
        }
        if let ("reach", [m, p, n, t]) = (word, &*rest.split('/').collect::<Vec<_>>()) {
            if let (Ok(m), Ok(p), Ok(n), Ok(t)) = (m.parse(), p.parse(), n.parse(), t.parse()) {
                return Ok(Step::Reach(m, p, n, t));
            }
        }
        // Which object: a run can make more of them than 32 bits count.
        if let ("keep" | "first", [m, p, n]) = (word, &*rest.split('/').collect::<Vec<_>>()) {
            if let (Ok(m), Ok(p), Ok(n)) = (m.parse(), p.parse(), n.parse().map(Serial)) {
                return Ok(if word == "keep" { Step::Keep(m, p, n) } else { Step::First(m, p, n) });
            }
        }
        let n: Option<Vec<u32>> = rest.split('/').map(|n| n.parse().ok()).collect();
        match (word, n.as_deref()) {
            ("", Some(&[m, p, t])) => Ok(Step::Thread(m, p, t)),
            ("older", Some(&[m, p, t, n])) => Ok(Step::Older(m, p, t, n)),
            ("drain", Some(&[m, p, t])) => Ok(Step::Drain(m, p, t)),
            ("later", Some(&[m, p, t])) => Ok(Step::Later(m, p, t)),
            ("late", Some(&[m, p, t, n, way])) => Ok(Step::Late(m, p, t, n, way)),
            ("deliver", Some(&[n])) => Ok(Step::Deliver(n)),
            ("send", Some(&[m, n])) => Ok(Step::Disk(m, BackgroundOp::Send(n))),
            ("page", Some(&[m, n, p])) => Ok(Step::Disk(m, BackgroundOp::Page(n, p))),
            ("commit", Some(&[m])) => Ok(Step::Disk(m, BackgroundOp::Commit)),
            ("written", Some(&[m, n])) => Ok(Step::Disk(m, BackgroundOp::Written(n))),
            ("refuse", Some(&[m, n, p])) => Ok(Step::Refuse(m, n, p)),
            ("evict", Some(&[m, n, p])) => Ok(Step::Evict(m, n, p)),
            ("tear", Some(&[m, n, p, from, to])) => Ok(Step::Tear(m, n, p, from, to)),
            ("rot", Some(&[m, n, at, bit])) => Ok(Step::Rot(m, n, at, bit)),
            ("settle", Some(&[m])) => Ok(Step::Settle(m)),
            ("collect", Some(&[m, p])) => Ok(Step::Collect(m, p, false)),
            ("forget", Some(&[m, p, t, frame, local])) => Ok(Step::Forget(m, p, t, frame, local)),
            ("fail", Some(&[m, p, t])) => Ok(Step::Fail(m, p, t)),
            ("short", Some(&[m, p, t, n])) => Ok(Step::Short(m, p, t, n)),
            ("early", Some(&[m, p, t])) => Ok(Step::Early(m, p, t)),
            ("wake", Some(&[m, p, t])) => Ok(Step::Wake(m, p, t)),
            ("shut", Some(&[m, p, t])) => Ok(Step::Shut(m, p, t)),
            ("partly", Some(&[m, p, t, n])) => Ok(Step::Partly(m, p, t, n)),
            ("overlook", Some(&[m, p, t])) => Ok(Step::Overlook(m, p, t)),
            ("high", Some(&[m, p, t])) => Ok(Step::High(m, p, t)),
            ("element", Some(&[m, p, t, n])) => Ok(Step::Element(m, p, t, n)),
            ("quick", Some(&[m, p, method, at])) => Ok(Step::Quick(m, p, method, at)),
            ("discard", Some(&[m, p, method])) => Ok(Step::Discard(m, p, method)),
            ("over", Some(&[m, p, t])) => Ok(Step::Over(m, p, t)),
            ("kill", Some(&[m, p])) => Ok(Step::Kill(m, p)),
            ("signal", Some(&[m, p, n])) => Ok(Step::Signal(m, p, n)),
            ("power", Some(&[m])) => Ok(Step::Power(m)),
            ("lose", Some(&[n])) => Ok(Step::Lose(n)),
            ("twice", Some(&[n])) => Ok(Step::Twice(n)),
            ("damage", Some(&[n])) => Ok(Step::Damage(n)),
            ("processors", Some(&[m, n])) => Ok(Step::Processors(m, n)),
            ("native-memory", Some(&[m, n])) if n < 8 => Ok(Step::NativeMemory(m, n)),
            ("arrive", Some(&[m, s, n])) => Ok(Step::Arrive(m, s, n)),
            ("reset", Some(&[m, s])) => Ok(Step::Reset(m, s)),
            ("give-up", Some(&[m, s])) => Ok(Step::GiveUp(m, s)),
            ("cut", Some(&[from, to])) => Ok(Step::Cut(from, to)),
            ("mend", Some(&[from, to])) => Ok(Step::Mend(from, to)),
            _ => Err(format!("no step is written \"{s}\"")),
        }
    }
}

/// What came of a step that was to load or store.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub(crate) enum Carried {
    /// Only what goes before it was done, such as its barrier on POWER: the thread still stands there.
    #[default]
    Nothing,
    Out,
    /// A compare-and-swap that stored nothing.
    NoStore,
    /// The thread goes on without it. Simple: a compare-and-swap of which the load was put off, too, counts as one that stores.
    PutOff,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_step_reads_back_as_it_was_written() {
        let texts =
            "0/0/1|throw 0/0/1/java.io.IOException: a/b is gone|older 0/0/1/2|drain 0/0/1|later 0/0/1|late 0/0/1/2/0|reach 0/0/7/2|deliver 3|lose 3|twice 3|damage 3|processors 0/2|\
            arrive 0/4/0|reset 0/4|give-up 0/4|cut 0/1|mend 0/1|send 0/3|page 0/3/1|commit 0|written 0/3|settle 0|\
            collect 0/0|collect 0/0/soft|keep 0/0/99|first 0/0/99|forget 0/0/1/2/3|fail 0/0/1|fail 0/0/1/EIO|short 0/0/1/9|early 0/0/1|wake 0/0/1|evict 0/3/1|shut 0/0/1|\
            partly 0/0/1/9|overlook 0/0/1|high 0/0/1|compile 0/0/12/0/5|quick 0/0/12/0|discard 0/0/12|over 0/0/1|\
            order 0/0/plain|order 0/0/own|intrinsic 0/0/all/off|power 0|kill 0/1|signal 0/1/15|tick 0/100|set 0/-5|\
            disk-space 0/-1|open-files 0/9|native-memory 0/5|disk-latency 0/5000000000|disk-bandwidth 0/1000000|delay 0/0/1/5000000000|refuse 0/3/1|tear 0/3/1/0/512|rot 0/3/9/7";
        for text in texts.split('|') {
            let step: Step = text.parse().unwrap();
            assert_eq!(step.to_string(), text);
        }
        // And the largest number that each can have.
        let (most, all) = (u32::MAX, u64::MAX);
        for step in [
            Step::Tick(most, all),
            Step::DiskLatency(most, all),
            Step::DiskBandwidth(most, all),
            Step::Latency(most, most, all),
            Step::Bandwidth(most, most, all),
            Step::Set(most, i64::MIN),
            Step::DiskSpace(most, i64::MAX),
        ] {
            assert_eq!(step.to_string().parse(), Ok(step));
        }
        assert!("tick 0/-1".parse::<Step>().is_err());
        assert!("fail 0/0/1/EIGHT".parse::<Step>().is_err());
        assert!("wander 0/0/1".parse::<Step>().is_err());
    }
}
