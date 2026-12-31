//! The virtual threads of a JVM. They are Java's objects, and [`World::threads`] has only the threads that carry them.

use super::inspect::calls_in;
use super::{Call, ThreadState, Value, Who};
use crate::jvm::thread::Frame;
use crate::jvm::{self, Jvm};
use crate::os::{Body, Process, Thread};
use crate::world::World;

const CLASS: &str = "java/lang/VirtualThread";
const THREAD: &str = "java/lang/Thread";

/// A virtual thread that was started and hasn't ended.
#[derive(Clone, PartialEq, Debug)]
pub struct VirtualThread {
    /// Its object, `java.lang.VirtualThread@4711`.
    pub object: i64,
    /// Empty if the program gave it none.
    pub name: String,
    /// As its `getState` has it.
    pub state: ThreadState,
    /// The monitor that it enters or waits on, or what it is parked for, if it says so: `java.lang.Object@4711`.
    pub on: Option<String>,
    /// The thread that carries it now.
    pub carrier: Option<Who>,
}

impl World {
    /// The virtual threads of a process, the oldest object first. Also those that nothing refers to any more, which wait for ever.
    pub fn virtual_threads(&self, (m, p): (u32, u32)) -> Vec<VirtualThread> {
        let Some(process) = self.process_of((m, p)) else { return vec![] };
        // They end with the JVM, without being told so.
        if process.threads.iter().all(|t| t.gone) {
            return vec![];
        }
        // The JDK numbers its states differently from version to version, and has a constant for each.
        let mut states = self.statics((m, p), "java.lang.VirtualThread");
        states.retain(|s| s.0 != "TRACE_PINNING_MODE");
        let state = |n: i64| states.iter().find(|s| s.1 == Value::Whole(n)).map_or("", |s| &*s.0);
        let all = self.objects_of((m, p), "java.lang.VirtualThread", usize::MAX);
        all.into_iter().filter_map(|at| process.virtual_thread((m, p), at as i64, state)).collect()
    }

    /// The calls that a virtual thread is in, by its object, the innermost first and without its carrier's own. None before it first
    /// runs and once it has ended.
    pub fn virtual_thread_calls(&self, of: (u32, u32), object: i64) -> Vec<Call> {
        let Some((process, jvm)) = self.process_of(of).and_then(|p| Some((p, p.jvm()?))) else { return vec![] };
        match process.stands(jvm, object).1 {
            Some(at) => {
                let mut calls = calls_in(jvm, at.frames, at.slots);
                calls.truncate(at.own);
                calls
            }
            None => vec![],
        }
    }
}

/// Where a virtual thread's frames are.
struct Stands<'a> {
    frames: &'a [Frame],
    slots: &'a [i64],
    /// So many of the frames, from the innermost out, are its own.
    own: usize,
    /// What it enters or waits on, or null.
    monitor: i64,
}

impl Process {
    fn virtual_thread<'a>(&self, (m, p): (u32, u32), at: i64, state: impl Fn(i64) -> &'a str) -> Option<VirtualThread> {
        /// It may also be suspended, by a debugger.
        const SUSPENDED: i64 = 1 << 8;
        let jvm = self.jvm()?;
        let state = state(self.word(jvm, at, CLASS, "state") & !SUSPENDED);
        if matches!(state, "NEW" | "TERMINATED" | "") {
            return None;
        }
        let (carrier, stands) = self.stands(jvm, at);
        let state = match (state, carrier) {
            ("RUNNING", Some((_, o))) => ThreadState::of(self.status(jvm, o.object)),
            ("PARKED" | "PINNED" | "WAIT", _) => ThreadState::Waiting,
            ("TIMED_PARKED" | "TIMED_PINNED" | "TIMED_WAIT", _) => ThreadState::TimedWaiting,
            ("BLOCKED", _) => ThreadState::Blocked,
            _ => ThreadState::Runnable,
        };
        let on = match (state, stands.map_or(0, |s| s.monitor)) {
            (ThreadState::Runnable, _) => 0,
            (_, 0) => self.word(jvm, at, THREAD, "parkBlocker"),
            (_, monitor) => monitor,
        };
        Some(VirtualThread {
            object: at,
            name: self.thread_object_name(at).unwrap_or_default(),
            state,
            on: (on != 0).then(|| self.place(on as u64)),
            carrier: carrier.map(|(t, _)| (m, p, t)),
        })
    }

    /// Who carries it now, and its frames: the carrier's innermost, or those that were put away.
    fn stands<'a>(&'a self, jvm: &'a Jvm, at: i64) -> (Option<(u32, &'a jvm::Thread)>, Option<Stands<'a>>) {
        let continuation = self.word(jvm, at, CLASS, "cont");
        let mut bodies = (0..).zip(&self.threads).filter_map(|(n, t)| match t {
            Thread { gone: false, body: Body::Jvm(o), .. } => Some((n, o)),
            _ => None,
        });
        let own = |o: &jvm::Thread| o.carries(continuation).filter(|n| *n > 0);
        let carrier = bodies.find(|(_, o)| o.current == at || own(o).is_some());
        if let Some((o, own)) = carrier.and_then(|(_, o)| Some((o, own(o)?))) {
            let monitor = o.monitor_ahead(jvm);
            return (carrier, Some(Stands { frames: &o.frames, slots: &o.slots, own, monitor }));
        }
        // HotSpot keeps the frames of one that waits by a chunk of its stack, and OpenJ9 by the continuation itself.
        let chunk = self.word(jvm, continuation, "jdk/internal/vm/Continuation", "tail");
        let away = jvm.put_away(chunk).or_else(|| jvm.put_away(continuation));
        (carrier, away.map(|(frames, slots, monitor)| Stands { frames, slots, own: frames.len(), monitor }))
    }
}
