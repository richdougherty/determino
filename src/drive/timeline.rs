//! When each thread ran, and what it waited for in between, over a whole history: what a profiler draws as a timeline.

use crate::drive::{ThreadState, Who};
use crate::world::World;

/// What a thread did for a while.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Did {
    /// It had its turns.
    Ran,
    /// It had none, and this was its state.
    Was(ThreadState),
}

impl Did {
    /// `RUNNING`, or the state as `Thread.State` names it.
    pub fn name(self) -> &'static str {
        match self {
            Did::Ran => "RUNNING",
            Did::Was(state) => state.name(),
        }
    }
}

/// From after so many steps of the history to after so many.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Span {
    pub from: u64,
    pub to: u64,
    pub did: Did,
}

/// A thread from its start to its end.
#[derive(Clone, Debug)]
pub struct Lane {
    pub who: Who,
    /// The first name that it had: at its end `main` has another one.
    pub name: Option<String>,
    /// Without gaps, each different from the one before it.
    pub spans: Vec<Span>,
}

impl Lane {
    fn goes_on(&mut self, from: u64, to: u64, did: Did) {
        if from == to {
            return;
        }
        match self.spans.last_mut() {
            Some(last) if last.did == did => last.to = to,
            _ => self.spans.push(Span { from: self.spans.last().map_or(from, |s| s.to), to, did }),
        }
    }
}

/// The lanes so far.
#[derive(Default)]
pub(super) struct Lanes {
    all: Vec<Lane>,
    /// Of each, its state after the last turn; none: it is gone.
    now: Vec<Option<ThreadState>>,
    /// The end of the last turn, or part of one.
    until: u64,
}

impl Lanes {
    /// A thread has had a turn, or a part of one, up to so many steps. Where it changed another's state, that is taken to be at its end.
    pub(super) fn turn(&mut self, world: &World, who: Who, to: u64) {
        let from = std::mem::replace(&mut self.until, to);
        for (lane, now) in self.all.iter_mut().zip(&mut self.now) {
            if let Some(state) = now.take().filter(|_| lane.who != who) {
                lane.goes_on(from, to, Did::Was(state));
            }
        }
        let its = self.lane(world, who);
        self.all[its].goes_on(from, to, Did::Ran);
        for w in world.waits() {
            let its = self.lane(world, w.who);
            self.now[its] = Some(w.state);
        }
    }

    /// Those that began in the last turn and did nothing yet have no spans.
    pub(super) fn all(self) -> Vec<Lane> {
        self.all.into_iter().filter(|l| !l.spans.is_empty()).collect()
    }

    fn lane(&mut self, world: &World, who: Who) -> usize {
        let its = self.all.iter().position(|l| l.who == who).unwrap_or(self.all.len());
        if its == self.all.len() {
            self.all.push(Lane { who, name: None, spans: vec![] });
            self.now.push(None);
        }
        let lane = &mut self.all[its];
        if lane.name.is_none() {
            lane.name = world.thread_name(who);
        }
        its
    }
}

/// The lanes as text, each `width` characters long, which share its steps evenly.
pub fn chart(lanes: &[Lane], width: usize) -> String {
    let spans = || lanes.iter().flat_map(|l| &l.spans);
    let (Some(from), Some(to)) = (spans().map(|s| s.from).min(), spans().map(|s| s.to).max()) else {
        return "no steps".into();
    };
    let width = (width.max(1) as u64).min(to - from);
    let edge = |i: u64| from + (to - from) * i / width;
    let name = |l: &Lane| l.name.clone().unwrap_or_else(|| format!("{}/{}/{}", l.who.0, l.who.1, l.who.2));
    let widest = lanes.iter().map(|l| name(l).chars().count()).max().unwrap_or(0);
    let mut lines = vec![format!("steps {from} to {to}, about {} for each character", (to - from).div_ceil(width))];
    for lane in lanes {
        let drawn: String = (0..width).map(|i| lane.mark(edge(i), edge(i + 1))).collect();
        lines.push(format!("{:widest$}  {}", name(lane), drawn.trim_end()));
    }
    lines.push("# running  + running part of the time  . runnable  B blocked  W waiting  T timed waiting".into());
    lines.join("\n")
}

impl Lane {
    /// What the thread did most from one step to another, or that it ran a little too.
    fn mark(&self, from: u64, to: u64) -> char {
        const MARKS: [(&str, char); 5] =
            [("RUNNING", '#'), ("RUNNABLE", '.'), ("BLOCKED", 'B'), ("WAITING", 'W'), ("TIMED_WAITING", 'T')];
        let shares = MARKS.map(|(state, mark)| {
            let of = self.spans.iter().filter(|s| s.did.name() == state);
            (of.map(|s| s.to.min(to).saturating_sub(s.from.max(from))).sum::<u64>(), mark)
        });
        let most = shares.iter().rev().max_by_key(|s| s.0).filter(|s| s.0 > 0).map_or(' ', |s| s.1);
        if most != '#' && shares[0].0 > 0 {
            '+'
        } else {
            most
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_chart_shows_what_each_thread_did_most_and_whether_it_ran() {
        let lane = |t: u32, name: Option<&str>, spans: &[(u64, u64, Did)]| Lane {
            who: (0, 0, t),
            name: name.map(String::from),
            spans: spans.iter().map(|&(from, to, did)| Span { from, to, did }).collect(),
        };
        let was = Did::Was;
        let lanes = [
            lane(0, Some("main"), &[(0, 40, Did::Ran), (40, 80, was(ThreadState::Waiting)), (80, 100, Did::Ran)]),
            lane(1, None, &[(20, 41, was(ThreadState::Runnable)), (41, 80, Did::Ran)]),
            lane(
                2,
                Some("t"),
                &[(20, 62, was(ThreadState::Blocked)), (62, 63, Did::Ran), (63, 100, was(ThreadState::TimedWaiting))],
            ),
        ];
        let chart = chart(&lanes, 10);
        let lines: Vec<_> = chart.lines().collect();
        assert_eq!(lines[0], "steps 0 to 100, about 10 for each character");
        assert_eq!(lines[1..4], ["main   ####WWWW##", "0/0/1    ..####", "t        BBBB+TTT"]);
        assert_eq!(super::chart(&[], 10), "no steps");
    }
}
