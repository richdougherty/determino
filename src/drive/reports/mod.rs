//! What a debugger shows of a whole history, as JSON that is the same for each front end: [`History::report`]. Only data, without
//! layout or colours. The fields are those of the structs here, and `docs/reference/reports.md` describes them.

mod findings;
mod interleaving;
mod profile;
mod snapshot;

use crate::drive::history::History;
use crate::drive::Who;
use crate::guest::Stop;
use serde::{Deserialize, Serialize};

/// The names that [`History::report`] knows.
pub const REPORTS: [&str; 5] = ["findings", "timeline", "profile", "snapshot", "interleaving"];

#[derive(Serialize)]
struct Timeline {
    /// Of the whole history.
    steps: u64,
    threads: Vec<Lane>,
}

#[derive(Serialize)]
struct Lane {
    thread: String,
    name: Option<String>,
    spans: Vec<Span>,
}

#[derive(Serialize)]
struct Span {
    start: u64,
    end: u64,
    state: &'static str,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Nothing {}

impl History {
    /// The report of this name, one of [`REPORTS`], as JSON. So are the options: an object, `{}` for none. The history is done again
    /// for it, but for a snapshot, and the world stays as it is. Findings can come from the world of an [`crate::drive::Analysis`] too, which has them noted.
    pub fn report(&mut self, name: &str, options: &str) -> Result<String, Stop> {
        match name {
            "findings" => json(&self.findings(&read(name, options)?)?),
            "timeline" => {
                let Nothing {} = read(name, options)?;
                json(&self.timeline_report()?)
            }
            "profile" => json(&self.profile_report(&read(name, options)?)?),
            "interleaving" => json(&self.interleaving_report(&read(name, options)?)?),
            "snapshot" => json(&snapshot::of(self, &read(name, options)?)),
            _ => Err(Stop(format!("there is no report {name:?}: it is one of {}", REPORTS.join(", ")))),
        }
    }

    fn timeline_report(&mut self) -> Result<Timeline, Stop> {
        let lanes = self.timeline()?;
        let steps = lanes.iter().filter_map(|l| l.spans.last()).map(|s| s.to).max().unwrap_or(0);
        let span = |s: &crate::drive::timeline::Span| Span { start: s.from, end: s.to, state: s.did.name() };
        let lane = |l: crate::drive::timeline::Lane| Lane {
            thread: id(l.who),
            name: l.name,
            spans: l.spans.iter().map(span).collect(),
        };
        Ok(Timeline { steps, threads: lanes.into_iter().map(lane).collect() })
    }
}

fn read<'a, T: Deserialize<'a>>(name: &str, options: &'a str) -> Result<T, Stop> {
    serde_json::from_str(options).map_err(|e| Stop(format!("the options of the report {name}: {e}")))
}

fn json(of: &impl Serialize) -> Result<String, Stop> {
    serde_json::to_string(of).map_err(|e| Stop(e.to_string()))
}

fn id((m, p, t): Who) -> String {
    format!("{m}/{p}/{t}")
}

/// Whether a place in the code, a class or a method, named with dots, is the JDK's own or the JVM's.
fn is_jdks(name: &str) -> bool {
    ["java.", "javax.", "jdk.", "sun.", "com.sun.", "the JVM's "].iter().any(|of| name.starts_with(of))
}
