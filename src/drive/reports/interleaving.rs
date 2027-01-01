//! What the threads did with one another, and with the places that are asked for, in the order of the steps.

use super::id;
use crate::drive::history::History;
use crate::drive::Point;
use crate::guest::Stop;
use serde::{Deserialize, Serialize};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Options {
    /// `shop.Till.total`, `HashMap.table`.
    #[serde(default)]
    places: Vec<String>,
    /// The first and the last step that are of interest, as the other reports count them.
    #[serde(default)]
    from: u64,
    to: Option<u64>,
}

#[derive(Serialize)]
pub(super) struct Report {
    events: Vec<Event>,
}

#[derive(Serialize)]
struct Event {
    step: u64,
    /// None: it was done by hand, after that step.
    thread: Option<String>,
    name: Option<String>,
    location: Option<String>,
    operation: &'static str,
    subject: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    loaded: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    stored: Option<String>,
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    is_stale: bool,
}

impl History {
    pub(super) fn interleaving_report(&mut self, o: &Options) -> Result<Report, Stop> {
        let places: Vec<_> = o.places.iter().map(|name| Point::Place(name.clone(), String::new())).collect();
        let world = self.replay_with(|w| {
            if !places.is_empty() {
                w.log_accesses(places);
            }
            w.log_interleaving();
        })?;
        let last = o.to.unwrap_or(u64::MAX);
        let text = |t: String| Some(t).filter(|t| !t.is_empty());
        let events = world.interleaving().into_iter().filter(|e| (o.from..=last).contains(&e.step)).map(|e| Event {
            step: e.step,
            thread: e.who.map(id),
            name: text(e.name),
            location: text(e.location),
            operation: e.does,
            subject: e.subject,
            loaded: e.loaded,
            stored: e.stored,
            is_stale: e.is_stale,
        });
        Ok(Report { events: events.collect() })
    }
}
