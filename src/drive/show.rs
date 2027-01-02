//! What a world has, as text: a step in the program's words, and each component of a machine.

use crate::disk::{BackgroundOp, FileKind};
use crate::drive::{Due, Pending, Who};
use crate::guest::{Bytes, IoTarget, PathCall, Request};
use crate::jvm::collect::DeadLocal;
use crate::jvm::intrinsics::Way;
use crate::jvm::limits::Fails;
use crate::memory::arm::{Barrier, Deferred};
use crate::memory::power;
use crate::memory::{Order, Swap};
use crate::net::sockets::Act;
use crate::net::sockets::{Socket, State};
use crate::os::Machine;
use crate::os::{Body, Process, Program};
use crate::world::{Step, World};
use determino_base::clock::{Clock, Deadline};

/// The parts of a machine that [`World::look`] shows, the network, and all machines at a glance. `writes` is what was
/// written to the disk and isn't safe yet, and `links` the ways between the machines and the packets on them.
pub const COMPONENTS: [&str; 18] = [
    "machines",
    "os",
    "processors",
    "clock",
    "threads",
    "memory",
    "stores",
    "locks",
    "jvm",
    "heap",
    "native",
    "compiler",
    "gone",
    "disk",
    "writes",
    "console",
    "net",
    "links",
];

impl World {
    /// A local that a thread can let go of, by the method's name and what it holds.
    fn idle_shown(&self, m: u32, p: u32, i: &DeadLocal) -> String {
        let Some(j) = self.jvm(m, p) else { return String::new() };
        let class = j.class_of_object(i.object).unwrap_or("");
        let at = i.safepoint.map_or("not at a safepoint".into(), |s| format!("safepoint: {}", s.name()));
        format!("local {} of {} holds {class} {}, {at}", i.local, j.name_of(i.method).unwrap_or_default(), i.object)
    }

    /// What it is that waits for a clock, in the program's words.
    pub fn describe_pending(&self, pending: &Pending) -> String {
        let m = pending.machine;
        match pending.due {
            Due::Thread(who) => {
                let name = self.thread_name(who).unwrap_or_else(|| format!("{}/{}/{}", who.0, who.1, who.2));
                format!("{name}: {}", self.describe(Step::Thread(who.0, who.1, who.2)))
            }
            Due::Datagram(n) => self.describe(Step::Deliver(n)),
            Due::Data(s) => self.describe(Step::Arrive(m, s, 0)),
            Due::Reset(s) => self.describe(Step::Reset(m, s)),
            Due::GiveUp(s) => self.describe(Step::GiveUp(m, s)),
        }
    }

    /// What a step is, in the program's words.
    pub fn describe(&self, step: Step) -> String {
        let shown = match step {
            Step::Thread(m, p, t) | Step::Older(m, p, t, _) => match self.next_request((m, p, t)) {
                Err(e) => e.to_string(),
                Ok(None) if self.has_thread((m, p, t)) => {
                    let gone = self.process((m, p, t)).threads.get(t).is_some_and(|t| t.gone);
                    if gone { "gone" } else { "waits for command" }.into()
                }
                Ok(None) => "not there".into(),
                Ok(Some(r)) => self.request((m, p, t), &r),
            },
            Step::Drain(m, p, t) if !self.has_thread((m, p, t)) => "not there".into(),
            Step::Drain(m, p, t) => match self.process((m, p, t)).memory.waiting(t).first() {
                Some(w) if w.leaves().is_some() => format!("releases {}", self.process((m, p, t)).place(w.at)),
                Some(w) => format!("{} = {}", self.process((m, p, t)).place(w.at), w.value),
                None => "nothing".into(),
            },
            Step::Later(m, p, t) => match self.next_request((m, p, t)) {
                Ok(Some(r)) => self.request((m, p, t), &r),
                _ => "nothing".into(),
            },
            Step::Late(m, p, t, n, _) if self.has_thread((m, p, t)) => {
                let process = self.process((m, p, t));
                process.memory.put_off(t).get(n as usize).map_or("nothing".into(), |l| process.later(l))
            }
            Step::Late(..) => "not there".into(),
            Step::Reach(m, p, n, t) => {
                let process = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize));
                let sent = process.and_then(|p| Some((p, p.memory.power()?.sent().find(|s| s.0 == n)?.1)));
                sent.map_or("nothing".into(), |(p, s)| format!("{} of thread {} to {t}", p.sent(&s.what), s.by))
            }
            Step::Deliver(n) | Step::Lose(n) | Step::Twice(n) | Step::Damage(n) => {
                self.network.find(n).map_or("nothing".into(), |p| p.to_string())
            }
            Step::Arrive(m, s, n) => match self.socket(m, s) {
                Some(s) if s.state == State::Connecting => format!("{} requests connection to {}", s.local, s.other()),
                Some(s) => {
                    let bytes: Vec<u8> =
                        s.way.bytes.iter().copied().take(if n == 0 { 40 } else { n as usize }).collect();
                    let more = if s.way.bytes.len() > bytes.len() && n == 0 { "..." } else { "" };
                    let text = match (s.way.greeting, bytes.is_empty()) {
                        (true, _) => "connection established".into(),
                        (_, true) => String::new(),
                        _ => format!("{:?}{more}", String::from_utf8_lossy(&bytes)),
                    };
                    let end = if s.way.end && n == 0 && !s.way.greeting { " the end" } else { "" };
                    format!("from {} to {} {}", s.local, s.other(), format!("{text}{end}").trim())
                }
                None => "no such socket".into(),
            },
            Step::Reset(m, s) | Step::GiveUp(m, s) => match self.socket(m, s) {
                Some(o) if matches!(step, Step::Reset(..)) => format!("from {} to {}", o.other(), o.local),
                Some(o) if self.asks_in_vain(m, s) => format!("{} sends a keepalive probe to {}", o.local, o.other()),
                Some(o) => format!("{} receives no response from {}", o.local, o.other()),
                None => "no such socket".into(),
            },
            Step::Cut(from, to) => format!("no packets from machine {from} reach machine {to}"),
            Step::Latency(from, to, n) => {
                format!("packets from machine {from} take {} ms to machine {to}", n as f64 / 1e6)
            }
            Step::Bandwidth(from, to, 0) => format!("the link from machine {from} to machine {to} has no bandwidth limit"),
            Step::Bandwidth(from, to, n) => format!("the link from machine {from} to machine {to} carries {n} bytes/s"),
            Step::Mend(from, to) => format!("packets from machine {from} reach machine {to} again"),
            Step::Disk(m, BackgroundOp::Send(n) | BackgroundOp::Page(n, _)) => {
                let all = self.machines.get(m as usize).map(|m| m.disk.path_of(n)).unwrap_or_default();
                all.unwrap_or("unlinked file".into())
            }
            Step::Disk(_, BackgroundOp::Written(_)) => "the drive writes one item from its cache to the disk".into(),
            Step::Disk(..) => "the oldest entry of the journal is committed to disk".into(),
            Step::Settle(_) => "all stores have reached memory".into(),
            Step::Collect(..) => "what nobody can reach is let go".into(),
            Step::Keep(m, p, n) | Step::First(m, p, n) => {
                let class = self.jvm(m, p).and_then(|j| j.class_of_object(n)).unwrap_or("nothing");
                let what =
                    if let Step::Keep(..) = step { "survives the next garbage collection" } else { "moves to the head of its list" };
                format!("{class} {what}")
            }
            Step::Forget(m, p, t, frame, local) => {
                let process = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize));
                let idle = process.map(|p| p.idle(t)).unwrap_or_default();
                match idle.iter().find(|i| (i.frame, i.local) == (frame, local)) {
                    Some(i) => self.idle_shown(m, p, i),
                    None => "nothing to forget".into(),
                }
            }
            Step::Fail(m, p, t) => match self.can_fail_now((m, p, t)) {
                Some(Fails::Stack) => "stack ends at this frame",
                Some(Fails::Heap) => "out of heap memory for object",
                Some(Fails::Start) => "thread limit reached",
                Some(Fails::SystemCall) => "requires an error name, e.g. fail 0/0/1/EIO",
                None => "no operation can fail",
            }
            .into(),
            Step::Compile(m, p, method, ..) | Step::Quick(m, p, method, _) | Step::Discard(m, p, method) => {
                self.jvm(m, p).and_then(|j| j.name_of(method)).unwrap_or("no method".into())
            }
            Step::Over(..) => "on-stack replacement to compiled loop".into(),
            Step::Shut(..) => "closes the listening socket, first half".into(),
            Step::Partly(m, p, t, _) => match self.next_request((m, p, t)) {
                Ok(Some(r)) => format!("partial transfer of {}", self.request((m, p, t), &r)),
                _ => "nothing".into(),
            },
            Step::Throw(m, p, t, thrown) => {
                let at = self.next_request((m, p, t));
                match at.ok().flatten() {
                    Some(_) => format!("throws {}", thrown.parts().0.replace('/', ".")),
                    None => "no thread to throw in".into(),
                }
            }
            Step::Refused(m, p, t, error) => match self.next_request((m, p, t)) {
                Ok(Some(r)) => format!("syscall returns {error} for {}", self.request((m, p, t), &r)),
                _ => "nothing".into(),
            },
            Step::Short(m, p, t, _) => match self.next_request((m, p, t)) {
                Ok(Some(r)) => format!("cap transfer size of {}", self.request((m, p, t), &r)),
                _ => "nothing".into(),
            },
            Step::Delay(m, p, t, _) => match self.next_request((m, p, t)) {
                Ok(Some(r)) => format!("nanoseconds elapsed in {}", self.request((m, p, t), &r)),
                _ => "nothing".into(),
            },
            Step::Overlook(..) => "notifies a thread that wakes up at that moment, so the notification is lost".into(),
            Step::High(..) => "accesses the high half first".into(),
            Step::Element(_, _, _, n) => format!("accesses element {n} of the vector first"),
            Step::Early(..) => "wakes up slightly before its timeout".into(),
            Step::Wake(..) => "spurious wakeup".into(),
            Step::Kill(..) => "the process is killed (SIGKILL)".into(),
            Step::Signal(..) => "the process receives the signal".into(),
            Step::InOrder(.., true) => "switches to sequential consistency".into(),
            Step::InOrder(.., false) => "switches to the processor's memory model".into(),
            Step::Intrinsic(.., Way::Java) => "runs the JDK's Java code instead of the intrinsic from the next call on".into(),
            Step::Intrinsic(.., Way::Compiled) => {
                "compiled code runs OpenJ9's own intrinsic from the next call on, and the interpreter the JDK's Java code".into()
            }
            Step::Intrinsic(.., way) => format!("runs HotSpot's intrinsic from the next call on, by {}", way.name()),
            Step::Power(_) => "power failure".into(),
            Step::Tick(..) => "CPU cycles elapse".into(),
            Step::Set(..) => "nanoseconds added to wall clock".into(),
            Step::Processors(..) => "processors available from now on".into(),
            Step::DiskLatency(..) => "nanoseconds of latency for each call that waits for the disk".into(),
            Step::DiskBandwidth(..) => "bytes that the disk writes per second; 0: no limit".into(),
            Step::NativeMemory(..) => "how errors in native memory are handled".into(),
            Step::OpenFiles(_, n) if n < 0 => "its processes have the default limit on open files".into(),
            Step::OpenFiles(..) => "max open file descriptors per process".into(),
            Step::DiskSpace(_, n) if n < 0 => "unlimited disk space".into(),
            Step::Refuse(m, n, _) | Step::Tear(m, n, ..) => {
                let named = self.machines.get(m as usize).and_then(|m| m.disk.path_of(n));
                let does = if let Step::Tear(..) = step { "has written part of the page" } else { "loses the write of that page" };
                format!("the drive {does} of {}", named.unwrap_or("unlinked file".into()))
            }
            Step::Evict(m, n, _) => {
                let named = self.machines.get(m as usize).and_then(|m| m.disk.path_of(n));
                format!("drop the cached page of {}", named.unwrap_or("unlinked file".into()))
            }
            Step::Rot(m, n, ..) => {
                let named = self.machines.get(m as usize).and_then(|m| m.disk.path_of(n));
                format!(
                    "flip bit in {} on disk",
                    named.unwrap_or("unlinked file".into())
                )
            }
            Step::DiskSpace(..) => "free pages on disk".into(),
        };
        format!("{step} {shown}")
    }

    fn socket(&self, m: u32, s: u32) -> Option<&Socket> {
        self.machines.get(m as usize)?.sockets.sockets.get(&s)
    }

    pub(super) fn request(&self, who: Who, r: &Request) -> String {
        let at = |a: &u64| self.process(who).place(*a);
        let value_of = |a: u64, v: i64| self.process(who).jvm().map_or(v, |j| j.value_of(a, v));
        let bytes = |b: &Bytes| format!("{:?}", String::from_utf8_lossy(&self.process(who).bytes(who.2, b)));
        let ends = |d: &Option<Deadline>| match d {
            Some(d) => format!(" until {} on the {:?} clock", d.at, d.clock).to_lowercase(),
            None => String::new(),
        };
        match r {
            Request::Own => {
                let shown = self.process(who).whereabouts(who.2);
                format!("own {}", shown.lines().next().unwrap_or("").trim())
            }
            Request::Loaded(_) => "a value that isn't loaded yet".into(),
            Request::Load { at: a, order: Order::Plain, .. } => format!("load {}", at(a)),
            Request::Load { at: a, order, .. } => format!("load {} {order:?}", at(a)),
            Request::Store { at: a, value, order: Order::Plain, .. } => {
                format!("store {} = {}", at(a), value_of(*a, *value))
            }
            Request::Store { at: a, value, order, .. } => {
                format!("store {} = {} {order:?}", at(a), value_of(*a, *value))
            }
            Request::Swap(Swap { at: a, old, new, .. }) => {
                format!("swap {} {} for {}", at(a), value_of(*a, *old), value_of(*a, *new))
            }
            Request::Fill { at: a, bytes } => format!("fill {} bytes at {a}", bytes.len()),
            Request::Put { at: a, bytes } => format!("store {} bytes at {}", bytes.len(), at(a)),
            Request::Wait { at: a, .. } => format!("wait {}", at(a)),
            Request::Woken { at: a, until, .. } => format!("woken {}{}", at(a), ends(until)),
            Request::Park(until) => format!("park{}", ends(until)),
            Request::Sleep(until) => format!("sleep{}", ends(&Some(*until))),
            Request::TryAgain { at: a, .. } => format!("try again {}", at(a)),
            Request::Room(u64::MAX) => "allocation that must fail".into(),
            Request::Room(n) => format!("allocate {n} bytes"),
            Request::TakeList(a) => format!("take {}", at(a)),
            Request::TakeFreed => "take the pending references".into(),
            Request::Again(a) => format!("again {}", at(a)),
            Request::Notify { at: a, all } => format!("notify{} {}", if *all { " all" } else { "" }, at(a)),
            Request::TryLock(a, _) => format!("try lock {}", at(a)),
            Request::Lock(a) => format!("lock {}", at(a)),
            Request::Wakes => "wake waiting thread".into(),
            Request::Unlock(a, _) => format!("unlock {}", at(a)),
            Request::Open { path, flags: 0, .. } => format!("open {}", bytes(path)),
            Request::Open { path, flags, .. } => format!("open {} flags {flags:#o}", bytes(path)),
            Request::Stat(IoTarget::Path(path)) => format!("stat {}", bytes(path)),
            Request::Stat(IoTarget::Itself(path)) => format!("stat {} itself", bytes(path)),
            Request::List(path) | Request::Find(path) => format!("list {}", bytes(path)),
            Request::Streams(path) => format!("list the streams of {}", bytes(path)),
            Request::CopyStreams { fd, to } => format!("copy the streams of {fd} to {to}"),
            Request::LinkOf { fd } => format!("read symlink target of fd {fd}"),
            Request::PathOf { fd } => format!("path of {fd}"),
            Request::Twin { fd } => format!("duplicate fd {fd}"),
            Request::Path { path, call } => match call {
                PathCall::Rename(to) => format!("rename {} to {}", bytes(path), bytes(to)),
                PathCall::Link(to) => format!("link {} as {}", bytes(path), bytes(to)),
                PathCall::MakeLink { to, .. } => format!("create link {} to {}", bytes(path), bytes(to)),
                PathCall::LinkTo => format!("read symlink target of {}", bytes(path)),
                call => format!("{call:?} {}", bytes(path)).to_lowercase(),
            },
            Request::Write { fd, bytes: b, .. } => format!("write fd {fd} {}", bytes(b)),
            Request::Sync { fd, contents_only, .. } => {
                format!("sync fd {fd}{}", if *contents_only { " (contents only)" } else { "" })
            }
            Request::Send { machine, port, bytes: b } => format!("send to {machine}:{port} {}", bytes(b)),
            r => format!("{r:?}").to_lowercase(),
        }
    }

    /// One component of a machine, as text. None: there is none of that name.
    pub fn look(&self, component: &str, m: u32) -> Option<String> {
        let machine = self.machines.get(m as usize)?;
        let mut out = String::new();
        match component {
            "disk" => out = self.disk_shown(m, machine),
            "gone" => out = self.gone_shown(m, machine),
            "console" => out = self.console(m),
            "clock" => out = self.clock_shown(m, machine),
            "net" => out = self.net_shown(m, machine),
            "links" => out = self.links_shown(),
            "writes" => out = self.writes_shown(m, machine),
            "machines" => out = self.machines_shown(),
            "os" => out = self.os_shown(m, machine),
            "processors" => out = self.processors_shown(m, machine),
            "heap" => out = self.heap_shown(m, machine),
            "compiler" => out = self.compiler_shown(m, machine),
            "native" => {
                for (p, process) in (0..).zip(&machine.processes).filter(|p| p.1.jvm().is_some()) {
                    out += &format!("process {m}/{p}: {}", process.native_shown());
                }
            }
            _ => {
                for (p, process) in (0..).zip(&machine.processes) {
                    out += &format!("process {m}/{p}\n");
                    process.look(component, &mut out, &|t| self.describe(Step::Thread(m, p, t)), &|t, r| {
                        machine.ready(p, t, r)
                    })?;
                }
            }
        }
        Some(out)
    }

    /// Every machine in a line, and what is between them.
    fn machines_shown(&self) -> String {
        let mut out = String::new();
        for (m, machine) in (0..).zip(&self.machines) {
            let threads: usize = machine.processes.iter().map(|p| p.threads.iter().filter(|t| !t.gone).count()).sum();
            let running = machine.processes.iter().filter(|p| p.ended.is_none()).count();
            let real = if self.passthrough_machine == Some(m) {
                ", this machine's filesystem, network, and clock"
            } else {
                ""
            };
            out += &format!(
                "machine {m} {}: {:?}, {}, {running} of {} processes running, {threads} threads{real}\n",
                machine.name,
                machine.system,
                std::net::Ipv4Addr::from(machine.sockets.ip),
                machine.processes.len()
            );
        }
        let (travelling, cut) = (self.network.travelling.len(), self.network.cut.len());
        out + &format!("network: {travelling} packets in flight, {cut} links cut\n")
    }

    /// The network between the machines: each way from one machine to another, open or cut, and each packet that is on
    /// its way, with whether a cut holds it.
    fn links_shown(&self) -> String {
        let name = |m: u32| self.machines.get(m as usize).map_or("", |m| &m.name);
        let all = 0..self.machines.len() as u32;
        let mut out = String::new();
        for (a, b) in all.clone().flat_map(|a| all.clone().map(move |b| (a, b))).filter(|(a, b)| a != b) {
            let how = if self.network.is_cut(a, b) { "cut" } else { "open" };
            let takes = match self.network.takes(a, b) {
                0 => String::new(),
                n => format!(", latency {} ms", n as f64 / 1e6),
            };
            let rate = self.network.bandwidth.get(&(a, b));
            let rate = rate.map_or(String::new(), |b| format!(", bandwidth {} bytes/s", b.bytes_per_second));
            out += &format!("link {a} {} to {b} {}: {how}{takes}{rate}\n", name(a), name(b));
        }
        for i in self.in_flight().iter().filter(|i| i.protocol == "tcp") {
            out += &format!("in flight: {i}\n");
        }
        for p in &self.network.travelling {
            let held = if self.network.is_cut(p.from, p.to) { ", held by the cut link" } else { "" };
            out += &format!("packet {}, machine {} to {}: {p}{held}\n", p.number, p.from, p.to);
        }
        out
    }

    /// What was written to a machine's disk and isn't safe yet: each thing that the disk still has to do, with the step
    /// that does it.
    fn writes_shown(&self, m: u32, machine: &Machine) -> String {
        let disk = &machine.disk;
        if disk.ext4.is_none() && disk.btrfs.is_none() && disk.apfs.is_none() {
            return "every write is on disk at once: this disk has no file system's rules\n".into();
        }
        let path = |n| disk.path_of(n).unwrap_or("unlinked file".into());
        let mut out = String::new();
        for op in disk.pending_actions() {
            let what = match op {
                BackgroundOp::Send(n) => format!("{}: dirty pages without allocated blocks", path(n)),
                BackgroundOp::Page(n, p) => format!("{}: page {p} is being written to disk", path(n)),
                BackgroundOp::Commit => "metadata changes (names, sizes, permissions) pending commit".into(),
                BackgroundOp::Written(_) => "data in the drive's write cache only".into(),
            };
            out += &format!("{what}  (step {})\n", Step::Disk(m, op));
        }
        if out.is_empty() {
            out = "everything written is on disk\n".into();
        }
        out
    }

    /// The system's tables: processes, their file descriptors and signals, and the open files that those lead to.
    fn os_shown(&self, m: u32, machine: &Machine) -> String {
        let mut out = format!("system {:?}\n", machine.system);
        if machine.disk_latency != 0 {
            out += &format!("disk latency {} ms\n", machine.disk_latency as f64 / 1e6);
        }
        if machine.disk_bandwidth != 0 {
            out += &format!("disk bandwidth {} bytes/s\n", machine.disk_bandwidth);
        }
        if machine.most_open != crate::os::MOST_OPEN {
            out += &format!("at most {} file descriptors per process\n", machine.most_open);
        }
        for (p, process) in (0..).zip(&machine.processes) {
            let program = match &process.program {
                Program::Jvm(j) => format!("java {} ({:?}, JDK {})", j.main, j.flavour, j.version.0),
                Program::Toy(_) => "a toy program".into(),
                Program::Scripted(_) => "a scripted program".into(),
            };
            let state = process.ended.map_or("running".into(), |status| format!("exited with {status}"));
            let parent = process.parent.map_or(String::new(), |n| format!(", parent {}", machine.number_of(n)));
            out += &format!("process {m}/{p}: pid {}{parent}, {program}, {state}\n", machine.number_of(p));
            out += &format!("  directory {}\n", process.directory);
            for (fd, n) in process.numbers.iter().enumerate() {
                if let Some(n) = n {
                    let what = machine.open.get(n).map_or("nothing".into(), |o| format!("{:?}", o.thing));
                    out += &format!("  fd {fd}: open file {n}, {what}\n");
                }
            }
            for (signal, action) in &process.heeds {
                out += &format!("  signal {signal}: {action:?}\n").to_lowercase();
            }
            for (t, call) in &process.calls {
                let signalled = if call.signalled { ", signalled" } else { "" };
                out += &format!("  thread {t} blocked in syscall on open file {}{signalled}\n", call.open);
            }
        }
        for (n, o) in &machine.open {
            out += &format!(
                "open file {n}: {:?}, offset {}, flags {:#o}, {} descriptors\n",
                o.thing, o.at, o.flags, o.users
            );
        }
        if !machine.typed.is_empty() || machine.typed_ends {
            let ends = if machine.typed_ends { ", EOF" } else { "" };
            out += &format!("console: {} bytes of input not read{ends}\n", machine.typed.len());
        }
        out
    }

    /// The processor: which it is, how its memory orders loads and stores, and what each thread has used of it.
    fn processors_shown(&self, m: u32, machine: &Machine) -> String {
        let c = &machine.counter;
        let mut out = format!("cycle counter: {} cycles at {} Hz, {} per step\n", c.cycles, c.hertz, c.pace);
        for (p, process) in (0..).zip(&machine.processes) {
            let memory = &process.memory;
            let architecture = process.architecture();
            let reports = process.jvm().map(|j| format!(", {} available processors reported to JVM", j.processors));
            let reports = reports.unwrap_or_default();
            let order = if memory.is_in_order() { ", sequential consistency for now" } else { "" };
            out += &format!("process {m}/{p}: {architecture}, memory model {}{order}{reports}\n", memory.model());
            for (t, thread) in process.threads.numbered() {
                let state = if thread.gone { ", gone" } else { "" };
                let (buffered, put_off) = (memory.waiting(t).len(), memory.put_off(t).len());
                out += &format!(
                    "  thread {t}: {} cycles, {buffered} stores in store buffer, {put_off} deferred{state}\n",
                    thread.cycles
                );
            }
        }
        out
    }

    /// The heap of each JVM: how full it is, and its objects by class, the classes with the most bytes first.
    fn heap_shown(&self, m: u32, machine: &Machine) -> String {
        let mut out = String::new();
        for (p, process) in (0..).zip(&machine.processes) {
            let Program::Jvm(j) = &process.program else { continue };
            let (used, most, limit) = j.heap_use();
            let limit = if limit == 0 { "unlimited".into() } else { format!("limit {limit}") };
            out += &format!("process {m}/{p}: {used} bytes used, {most} max, {limit}\n");
            let mut classes: Vec<_> = j.allocated().into_iter().collect();
            classes.sort_by_key(|(name, (_, bytes))| (std::cmp::Reverse(*bytes), name.clone()));
            let (objects, bytes) = classes.iter().fold((0, 0), |n, c| (n.0 + c.1 .0, n.1 + c.1 .1));
            out += &format!("{:>9} {:>11}  class\n", "objects", "bytes");
            for (name, (objects, bytes)) in &classes {
                out += &format!("{objects:>9} {bytes:>11}  {name}\n");
            }
            out += &format!("{objects:>9} {bytes:>11}  total\n");
        }
        out
    }

    /// What each JVM's compilers made: of which method, by which compiler, what was chosen, and the code itself.
    fn compiler_shown(&self, m: u32, machine: &Machine) -> String {
        let mut out = String::new();
        for (p, process) in (0..).zip(&machine.processes) {
            let Program::Jvm(j) = &process.program else { continue };
            let (compiled, called) = j.compiled_count();
            out += &format!(
                "process {m}/{p}: {compiled} methods compiled, {} interpreted\n",
                called - compiled.min(called)
            );
            for (id, c, by, runs) in j.all_compiled() {
                let name = j.name_of(c.of).unwrap_or_default();
                let from = if c.entry == 0 { String::new() } else { format!(" from instruction {}", c.entry) };
                let state = match (c.gone, runs) {
                    (true, _) => ", discarded",
                    (_, true) => "",
                    _ => ", inactive",
                };
                out += &format!("{name}{from}: compiled by {by} with {}, as method {id}{state}\n", c.number);
                for choice in &c.choices {
                    out += &format!("  {} {} of {}: {}\n", choice.about, choice.taken, choice.of, choice.what);
                }
                for (i, line) in j.disassemble(id).iter().enumerate() {
                    out += &format!("  {i:5} {line}\n");
                }
            }
        }
        out
    }

    fn disk_shown(&self, m: u32, machine: &Machine) -> String {
        let mut out = String::new();
        for f in self.list_files(m, "/").unwrap_or_default() {
            let to = machine.disk.nodes.get(&f.inode).filter(|_| f.kind == "symlink" && !f.is_unlinked);
            let to =
                to.and_then(|n| if let FileKind::File(b) = &n.what { Some(String::from_utf8_lossy(b)) } else { None });
            out += &format!("{f}{}\n", to.map_or(String::new(), |to| format!(", -> {to}")));
        }
        if let Some(e) = &machine.disk.ext4 {
            let (changes, pages) = e.waiting();
            out += &format!("not on disk yet: {changes} changes in the journal, {pages} dirty pages\n");
        }
        if let Some(b) = &machine.disk.btrfs {
            let (changed, pages) = b.waiting();
            out += &format!("not on disk yet: {changed} files and directories, {pages} dirty pages\n");
        }
        if let Some(a) = &machine.disk.apfs {
            let (pages, given) = a.waiting();
            out += &format!("not on disk yet: {pages} dirty pages; {given} items in the drive's write cache\n");
        }
        for (n, o) in &machine.open {
            out += &format!("open file {n}: {:?} at {}, {} file descriptors\n", o.thing, o.at, o.users);
        }
        for (p, process) in (0..).zip(&machine.processes) {
            for (t, h) in &process.halves {
                let (what, of) = (if h.writes { "written" } else { "read" }, h.open);
                out +=
                    &format!("thread {t} of process {p} has {what} {} of {} bytes: open file {of}\n", h.done, h.count);
            }
        }
        let lock = |l: &crate::os::locks::FileLock| {
            let how = if l.shared { ", shared" } else { "" };
            format!("{:?} has locked {:?} from {} to {}{how}\n", l.holder, l.place, l.from, l.to)
        };
        machine.file_locks.held.iter().for_each(|l| out += &lock(l));
        for ((p, t), l) in &machine.file_locks.wanted {
            out += &format!("thread {t} of process {p} waiting until {}\n", lock(l));
        }
        out
    }

    fn gone_shown(&self, m: u32, machine: &Machine) -> String {
        let mut out = String::new();
        for (p, process) in (0..).zip(&machine.processes) {
            let class = |n| self.jvm(m, p).and_then(|j| j.class_of_object(n)).unwrap_or("");
            for g in process.gc_candidates(false) {
                let (o, r) = (g.object, g.reference);
                out += &format!("{} {o} of {} {r}\n", class(o), class(r));
            }
            for t in process.threads.numbers() {
                for i in process.idle(t) {
                    let step = Step::Forget(m, p, t, i.frame, i.local);
                    out += &format!("{step}: {}\n", self.idle_shown(m, p, &i));
                }
            }
        }
        out
    }

    fn clock_shown(&self, m: u32, machine: &Machine) -> String {
        let (c, k) = (&machine.counter, &machine.clocks);
        let mut out = format!(
            "{} cycles at {} Hz, {} per step\nmonotonic {}\nwall clock {}\n",
            c.cycles,
            c.hertz,
            c.pace,
            k.read(c, Clock::Monotonic),
            k.read(c, Clock::Real)
        );
        for (p, process) in (0..).zip(&machine.processes) {
            for t in process.threads.numbers() {
                if let Some(n) = machine.next_request(p, t).ok().flatten().and_then(|r| machine.timer(p, t, &r)) {
                    out += &format!(
                        "{m}/{p}/{t} has {n} cycles left
"
                    );
                }
            }
        }
        out
    }

    fn net_shown(&self, _m: u32, machine: &Machine) -> String {
        let mut out = String::new();
        for (n, s) in &machine.sockets.sockets {
            out += &format!("socket {n}: {s}\n");
        }
        for (n, p) in &machine.sockets.pipes {
            let bytes: usize = p.pages.iter().map(|p| p.1.len()).sum();
            out += &format!("pipe {n}: {bytes} bytes buffered, {} readers, {} writers\n", p.readers, p.writers);
        }
        for (n, w) in &machine.sockets.watches {
            let of: Vec<_> = w.interests.iter().map(|i| format!("{} for {:#x}", i.number, i.events)).collect();
            out += &format!("watch {n}: {}\n", of.join(", "));
        }
        for (n, c) in &machine.sockets.changes {
            let of: Vec<_> = c.watches.iter().map(|(w, of)| format!("{w} of {:?} for {:#x}", of.0, of.1)).collect();
            out += &format!("inotify {n}: {}; {} events\n", of.join(", "), c.events.len());
        }
        for (n, q) in &machine.sockets.queues {
            let what = |writes| if writes { "write" } else { "read" };
            let of: Vec<_> = q.entries.iter().map(|e| format!("{} to {}", e.number, what(e.writes))).collect();
            out += &format!("kqueue {n}: {}\n", of.join(", "));
        }
        for (n, told) in &machine.sockets.ports {
            let joined = machine.sockets.joined.iter().filter(|j| j.1 .0 == *n);
            let keys: Vec<_> = joined.map(|(open, (_, key))| format!("open file {open} as {key}")).collect();
            out += &format!("completion port {n}: {}\n", keys.join(", "));
            for c in told {
                out += &format!("  to tell: {:#x} of {}, {} bytes, error {}\n", c.overlapped, c.key, c.bytes, c.error);
            }
        }
        for b in &machine.sockets.begun {
            let what = match &b.act {
                Act::Receive(_) => "to read".into(),
                Act::Send(all, done) => format!("write: {done} of {} bytes transferred", all.len()),
                Act::Accept(_) => "to accept".into(),
                act @ Act::Connect(_) | act @ Act::Lock(..) | act @ Act::Done(_) | act @ Act::Changes(..) => {
                    format!("{act:?}").to_lowercase()
                }
            };
            out += &format!("in-flight {:#x} on open file {}: {what}\n", b.overlapped, b.open);
        }
        for (from, to) in &self.network.cut {
            out += &format!("cut from {from} to {to}\n");
        }
        for p in &self.network.travelling {
            out += &format!("travelling: {}\n", self.describe(Step::Deliver(p.number)));
        }
        for (port, all) in &machine.inbox {
            for b in all {
                out += &format!("arrived on {port}: {:?}\n", String::from_utf8_lossy(b));
            }
        }
        out
    }
}

impl Process {
    fn later(&self, l: &Deferred) -> String {
        match l {
            Deferred::Barrier(Barrier::Full) => "all before all".into(),
            Deferred::Barrier(Barrier::Light) => "all before all (lwsync)".into(),
            Deferred::Barrier(Barrier::Loads) => "loads before all".into(),
            Deferred::Barrier(Barrier::Stores) => "stores before stores".into(),
            Deferred::Barrier(Barrier::ToStores) => "all before stores".into(),
            Deferred::Barrier(Barrier::StoresToLoads) => "stores before loads".into(),
            Deferred::Barrier(Barrier::FromStores) => "stores before all".into(),
            Deferred::Load(o) => format!("load {}", self.place(o.part.at())),
            Deferred::Swap { load, swap, .. } => {
                let new =
                    if swap.known.open().is_some() { "value not yet loaded".into() } else { swap.new.to_string() };
                format!("swap {} {} for {new}", self.place(load.part.at()), swap.old)
            }
            Deferred::LetsGo(lock) => format!("unlock {}", self.place(*lock)),
            Deferred::Frees(lock) => format!("unlock {} with plain store", self.place(*lock)),
            Deferred::Store { part, value, known, releases, loaded, .. } => {
                let value = if known.open().is_some() { "value not yet loaded".into() } else { value.to_string() };
                let releases = if *releases { " Releases" } else { "" };
                let releases =
                    format!("{releases}{}", if loaded.is_some() { ", of a CAS that already loaded" } else { "" });
                format!("store {} = {value}{releases}", self.place(part.at()))
            }
        }
    }

    fn sent(&self, what: &power::SentKind) -> String {
        match what {
            power::SentKind::Store { part, value } => format!("store {} = {value}", self.place(part.at())),
            power::SentKind::LetsGo(lock) => format!("unlock {}", self.place(*lock)),
            power::SentKind::Barrier(Barrier::Full) if self.memory.is_of_32_bits() => "dmb".into(),
            power::SentKind::Barrier(Barrier::Full) => "sync".into(),
            power::SentKind::Barrier(Barrier::Stores) => "dmb st".into(),
            power::SentKind::Barrier(_) => "lwsync".into(),
        }
    }

    /// Stores that not everyone has yet: on their way, put off, or waiting in a thread's buffer.
    fn stores_shown(&self, out: &mut String) {
        for (n, s) in self.memory.power().into_iter().flat_map(|p| p.sent()) {
            let missing: Vec<_> = s.missing.iter().map(|t| t.to_string()).collect();
            let missing = if missing.is_empty() { "nobody".into() } else { missing.join(", ") };
            *out += &format!("store {n} is in flight: {} of thread {}; missing: {missing}\n", self.sent(&s.what), s.by);
        }
        for t in self.threads.numbers() {
            for l in self.memory.put_off(t) {
                *out += &format!("thread {t} deferred: {}\n", self.later(l));
            }
            for w in self.memory.waiting(t) {
                *out += &match w.leaves() {
                    Some(lock) => format!("queued in thread {t}'s store buffer: release {}\n", self.place(lock)),
                    None => format!("queued in thread {t}'s store buffer: {} = {}\n", self.place(w.at), w.value),
                };
            }
        }
    }

    fn look(
        &self,
        component: &str,
        out: &mut String,
        describe: &dyn Fn(u32) -> String,
        ready: &dyn Fn(u32, &Request) -> bool,
    ) -> Option<()> {
        match component {
            "threads" => {
                for (t, thread) in self.threads.numbered() {
                    let waits = match (&self.program, &thread.body) {
                        (Program::Jvm(j), Body::Jvm(b)) if !thread.gone => b.next(j).is_ok_and(|r| !ready(t, &r)),
                        (Program::Toy(y), Body::Toy(b)) if !thread.gone => b.next(y).is_ok_and(|r| !ready(t, &r)),
                        _ => false,
                    };
                    *out += &format!("{}{}\n", describe(t), if waits { " (waits)" } else { "" });
                    if !thread.gone {
                        *out += &self.whereabouts(t);
                    }
                }
                if let Program::Jvm(j) = &self.program {
                    *out += &crate::jvm::continuations::shown(j);
                }
                if let Some(status) = self.ended {
                    *out += &format!("exited with {status}\n");
                }
            }
            "memory" => {
                let mut from = 0;
                while let Some(a) = self.memory.written(from) {
                    let (name, at, size, value) = self.value(a);
                    *out += &format!("{name} = {value}\n");
                    from = at + size as u64;
                }
                self.stores_shown(out);
            }
            "stores" => self.stores_shown(out),
            "locks" => {
                let name = |who: &crate::os::monitors::Owner| match who.0 {
                    t if t < 0 => self.place(-t as u64),
                    t => format!("thread {t}"),
                };
                for (a, (who, n)) in &self.monitors.locks {
                    *out += &format!("{}: owned by {}, entry count {n}\n", self.place(*a), name(who));
                }
                for (a, w) in self.monitors.reservations.all() {
                    use crate::os::reservations::Word;
                    let of = match w {
                        Word::Reserved { by: Some(t) } => format!("reserved for thread {t}"),
                        Word::Learning { by: Some(t), times } => {
                            format!("may be reserved for thread {t}, entered {times} times")
                        }
                        Word::Flat | Word::Learning { .. } | Word::Reserved { .. } => continue,
                    };
                    *out += &format!("{}: {of}\n", self.place(a));
                }
                for (a, q) in &self.monitors.queues {
                    let all: Vec<_> = q.all.iter().map(|w| name(&w.who)).collect();
                    let next = q.next.iter().map(|n| format!("; next: {}", name(n))).collect::<String>();
                    *out += &format!("{}: blocked: {}{next}\n", self.place(*a), all.join(", "));
                }
                for (a, w) in &self.monitors.waiting {
                    let all: Vec<_> = w.iter().map(|w| name(&w.who)).collect();
                    *out += &format!("{}: waiting: {}\n", self.place(*a), all.join(", "));
                }
                if !self.monitors.permits.is_empty() {
                    *out += &format!("threads with a park permit: {:?}\n", self.monitors.permits);
                }
            }
            "jvm" => {
                if let Program::Jvm(j) = &self.program {
                    *out += &j.class_summary();
                }
            }
            _ => return None,
        }
        Some(())
    }
}
