//! Why a world rests, and what each of its threads waits for.

use super::Who;
use crate::guest::{Request, Stop};
use crate::net::sockets::State;
use crate::os::{Body, Program, Thing, Thread};
use crate::world::{Step, World};

/// What a thread of a JVM does, in the words of `Thread.State`.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum ThreadState {
    Runnable,
    /// Before a monitor that another thread has.
    Blocked,
    Waiting,
    TimedWaiting,
}

/// JVMTI's bit of a thread that is blocked entering a monitor.
pub(super) const BLOCKED: i64 = 0x400;

impl ThreadState {
    /// Of JVMTI's bits.
    pub(super) fn of(status: i64) -> Self {
        match status {
            s if s & BLOCKED != 0 => ThreadState::Blocked,
            s if s & 0x20 != 0 => ThreadState::TimedWaiting,
            s if s & 0x10 != 0 => ThreadState::Waiting,
            _ => ThreadState::Runnable,
        }
    }

    /// As `Thread.State` writes it: `TIMED_WAITING`.
    pub fn name(self) -> &'static str {
        match self {
            ThreadState::Runnable => "RUNNABLE",
            ThreadState::Blocked => "BLOCKED",
            ThreadState::Waiting => "WAITING",
            ThreadState::TimedWaiting => "TIMED_WAITING",
        }
    }
}

/// A thread, and what it waits for.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Waits {
    pub who: Who,
    pub state: ThreadState,
    /// The monitor or the lock, as `java.lang.Object@4711`, or `initialization of A`, where another thread is initializing
    /// a class that this one needs. The state is then `Runnable`, as a JVM has it.
    pub on: Option<String>,
    /// The thread that has it, or that initializes the class.
    pub owner: Option<Who>,
}

/// Why nothing goes on in a world, or that something does.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Rest {
    /// A thread can do its next step.
    Goes,
    /// No thread is left.
    Over,
    /// These wait for one another in a circle. Nothing here ends that.
    Deadlock(Vec<Who>),
    /// Only time is left: these ticks bring the first wait of each machine to its end.
    Time(Vec<Step>),
    /// No thread can go, and time brings nothing, but these steps of the machines are left: stores that wait, packets
    /// on their way, what a disk has still to write.
    Held(Vec<Step>),
    /// Threads wait for what nothing here brings: input, a peer, a `notify`.
    Waits,
}

impl Rest {
    /// One word for which it is: `goes`, `over`, `deadlock`, `time`, `held` or `waits`.
    pub fn kind(&self) -> &'static str {
        match self {
            Rest::Goes => "goes",
            Rest::Over => "over",
            Rest::Deadlock(_) => "deadlock",
            Rest::Time(_) => "time",
            Rest::Held(_) => "held",
            Rest::Waits => "waits",
        }
    }

    /// The threads of a deadlock, and the steps that are left where only time or the machines' own steps are.
    pub fn parts(self) -> (Vec<Who>, Vec<Step>) {
        match self {
            Rest::Deadlock(threads) => (threads, vec![]),
            Rest::Time(steps) | Rest::Held(steps) => (vec![], steps),
            _ => (vec![], vec![]),
        }
    }
}

impl World {
    /// Whether the thread has returned from `main` and waits for the other threads to end. Its Thread object has
    /// ended; a thread dump of a JVM calls the thread `DestroyJavaVM`, and says that it is runnable.
    pub fn ends_jvm(&self, who: Who) -> bool {
        matches!(self.next_request(who), Ok(Some(Request::Last)))
    }

    /// What each thread of the JVMs waits for; those that are gone aren't among them. The thread that
    /// [`World::ends_jvm`] is runnable.
    pub fn waits(&self) -> Vec<Waits> {
        let mut all = vec![];
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                for (t, status, what, owner) in process.threads_waits() {
                    let state = ThreadState::of(status);
                    let on = (what != 0).then(|| process.place(what as u64));
                    all.push(Waits { who: (m, p, t), state, on, owner: owner.map(|o| (m, p, o)) });
                }
                for (t, class, other) in process.classes_ahead() {
                    if let Some(w) = all.iter_mut().find(|w| w.who == (m, p, t)) {
                        (w.on, w.owner) = (Some(format!("initialization of {class}")), Some((m, p, other)));
                    }
                }
                let ends = (0..process.threads.len() as u32).map(|t| (m, p, t)).filter(|t| self.ends_jvm(*t));
                let ends: Vec<Who> = ends.filter(|t| all.iter().all(|w| w.who != *t)).collect();
                all.extend(ends.iter().map(|t| Waits { who: *t, state: ThreadState::Runnable, on: None, owner: None }));
            }
        }
        all.sort_by_key(|w| w.who);
        all
    }

    /// The threads that wait for ever, and what for: only threads that wait so themselves can come to that object, so nobody is
    /// left to wake them. For example, a thread that waits for a future which nothing else refers to.
    pub fn leaked_threads(&self) -> Vec<(Who, String)> {
        let mut all = vec![];
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                let goes = |t: u32| !matches!(self.can_go((m, p, t)), Ok(false));
                all.extend(process.leaked(goes).into_iter().map(|(t, o)| ((m, p, t), process.place(o as u64))));
            }
        }
        all
    }

    /// The threads that wait for one another in a circle, for monitors, for the locks of `java.util.concurrent`,
    /// or for classes that another initializes.
    pub fn deadlocked(&self) -> Vec<Who> {
        let mut all = vec![];
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                all.extend(process.circle().into_iter().map(|t| (m, p, t)));
            }
        }
        all
    }

    /// Whether the thread is one of a `java.lang.ref.Cleaner` and waits for the next object to clean up after. It looks
    /// every minute whether its cleaner is still in use, for ever, and nothing else comes of that.
    pub(super) fn is_idle_cleaner(&self, who: Who) -> bool {
        let Some(process) = self.process_of((who.0, who.1)) else { return false };
        match (process.jvm(), process.threads.get(who.2 as usize)) {
            (Some(jvm), Some(Thread { gone: false, body: Body::Jvm(t), .. })) => jvm.is_idle_cleaner(t),
            _ => false,
        }
    }

    /// Whether time goes by for idle cleaners alone: nobody else waits for a moment, and nothing is on its way.
    pub(super) fn is_time_for_cleaners_only(&self, can: &[Step]) -> Result<bool, Stop> {
        let mut of_threads = 0;
        for (m, machine) in (0..).zip(&self.machines) {
            let mut timed = false;
            for who in
                (0..).zip(&machine.processes).flat_map(|(p, of)| (0..of.threads.len() as u32).map(move |t| (p, t)))
            {
                let Some(r) = machine.next_request(who.0, who.1)? else { continue };
                if machine.timer(who.0, who.1, &r).is_some() {
                    if !self.is_idle_cleaner((m, who.0, who.1)) {
                        return Ok(false);
                    }
                    timed = true;
                }
            }
            of_threads += (timed && !machine.counter.is_set) as usize;
        }
        // Each machine has one tick for its threads. Any other is for the network.
        Ok(can.iter().filter(|s| matches!(s, Step::Tick(..))).count() == of_threads)
    }

    /// Why nothing goes on, by what [`World::can`] has left.
    pub fn rest(&self) -> Result<Rest, Stop> {
        // On Windows a timed wait can end a little early: that is time going by too.
        let can: Vec<Step> = self.can()?.into_iter().filter(|s| !matches!(s, Step::Early(..))).collect();
        let is_a_machines = |s: &Step| {
            use Step::*;
            matches!(
                s,
                Drain(..)
                    | Late(..)
                    | Reach(..)
                    | Deliver(_)
                    | Arrive(..)
                    | Reset(..)
                    | GiveUp(..)
                    | Disk(..)
                    | Tick(..)
            )
        };
        if can.iter().any(|s| !is_a_machines(s)) {
            return Ok(Rest::Goes);
        }
        let circle = self.deadlocked();
        if !circle.is_empty() {
            return Ok(Rest::Deadlock(circle));
        }
        if self.threads().into_iter().all(|t| self.is_gone(t)) {
            return Ok(Rest::Over);
        }
        let is_for_cleaners = self.is_time_for_cleaners_only(&can)?;
        let (ticks, others): (Vec<Step>, Vec<Step>) = can.into_iter().partition(|s| matches!(s, Step::Tick(..)));
        Ok(match (others.is_empty(), ticks.is_empty()) {
            (false, _) => Rest::Held(others),
            (true, false) if !is_for_cleaners => Rest::Time(ticks),
            (true, _) => Rest::Waits,
        })
    }

    /// [`World::rest`] in words, with each thread that waits and for whom.
    pub fn rest_shown(&self) -> Result<String, Stop> {
        let name = |who: Who| {
            let named = self.thread_name(who).map_or(String::new(), |n| format!(" \"{n}\""));
            format!("{}/{}/{}{named}", who.0, who.1, who.2)
        };
        let mut out = match self.rest()? {
            Rest::Goes => "a thread can continue\n".to_string(),
            Rest::Over => "done: no threads remaining\n".to_string(),
            Rest::Deadlock(all) => {
                let names: Vec<_> = all.into_iter().map(name).collect();
                format!("deadlock: {} are waiting for each other\n", names.join(", "))
            }
            Rest::Time(ticks) => {
                let ticks: Vec<_> = ticks.iter().map(|t| t.to_string()).collect();
                format!("only timed waits remain: {}\n", ticks.join(", "))
            }
            Rest::Held(steps) => {
                let steps: Vec<_> = steps.iter().map(|s| s.to_string()).collect();
                format!("no runnable threads; pending: {}\n", steps.join(", "))
            }
            Rest::Waits => "idle: the threads wait for events that nothing in this world can cause\n".to_string(),
        };
        for w in self.waits().into_iter().filter(|w| w.state != ThreadState::Runnable || w.owner.is_some()) {
            if let (ThreadState::Runnable, Some(owner), Some(on)) = (w.state, w.owner, &w.on) {
                let process = &self.machines[w.who.0 as usize].processes[w.who.1 as usize];
                let own = process.initializes(w.who.2);
                let own = if own.is_empty() { String::new() } else { format!("initializing {}, ", own.join(", ")) };
                out += &format!("  {} {own}waiting for {on} by {}\n", name(w.who), name(owner));
                continue;
            }
            let state = w.state.name();
            let on = w.on.map_or(String::new(), |on| format!(" on {on}"));
            let owner = w.owner.map_or(String::new(), |o| format!(", held by {}", name(o)));
            out += &format!("  {} {state}{on}{owner}\n", name(w.who));
        }
        for (who, on) in self.leaked_threads() {
            out += &format!("  {} is leaked: {on} is unreachable from any live thread\n", name(who));
        }
        for n in self.missed_notifications().iter().filter(|n| n.is_direct) {
            out += &format!("  {}\n", n.told());
        }
        let sockets = self.socket_states();
        for s in &sockets {
            let from = s.remote.map_or(String::new(), |r| format!(" (from {r})"));
            let to = s.remote.map_or(String::new(), |r| format!(" to {r}"));
            let reads = if s.state == State::Listening { "accept" } else { "read" };
            let writes = if s.state == State::Connecting { "connect" } else { "write" };
            for &who in &s.readers {
                out += &format!("  {} blocked in {reads} on {}{from}\n", name(who), s.local);
            }
            for &who in &s.writers {
                out += &format!("  {} blocked in {writes} on {}{to}\n", name(who), s.local);
            }
        }
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                for (&t, call) in &process.calls {
                    let what = match machine.open.get(&call.open).map(|o| &o.thing) {
                        Some(Thing::Watch(_) | Thing::Queue(_) | Thing::Port(_)) => "select",
                        Some(Thing::Pipe { writes: true, .. }) => "write on a pipe",
                        Some(Thing::Pipe { .. }) => "read on a pipe",
                        _ => continue,
                    };
                    out += &format!("  {} blocked in {what}\n", name((m, p, t)));
                }
            }
        }
        for s in sockets.into_iter().filter(|s| !s.datagram && s.process.is_some()) {
            let remote = s.remote.map_or(String::new(), |r| format!(" (from {r})"));
            if s.unread > 0 {
                let process = s.process.and_then(|p| self.machines[s.machine as usize].processes.get(p as usize));
                // What a script plays reads when the script says so.
                let is_played = process.is_some_and(|p| matches!(p.program, Program::Scripted(_)));
                let asked = if is_played || s.is_asked_for() { "" } else { " with no reader or selector" };
                out += &format!("  {}{remote} has {} bytes in receive buffer{asked}\n", s.local, s.unread);
            }
            if s.unsent > 0 {
                let to = s.remote.map_or(String::new(), |r| format!(" to {r}"));
                out += &format!("  {} has {} bytes{to} in send buffer or in flight\n", s.local, s.unsent);
            }
        }
        Ok(out)
    }
}
