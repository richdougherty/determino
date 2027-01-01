//! Places in a history that have names, to go back or on to. They are saved with it: so a session can be handed to somebody else
//! with what is worth a look.

use super::History;
use crate::drive::Who;
use crate::guest::Stop;
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Bookmark {
    pub name: String,
    pub note: String,
    /// The thread to look at there.
    pub thread: Option<Who>,
    /// As [`crate::world::World::steps_done`] counted there.
    pub step: u64,
    /// As [`History::steps`] did.
    pub(super) at: u64,
}

impl History {
    /// Gives this moment a name. One of the same name goes. A thread that isn't there can't be looked at.
    pub fn bookmark(&mut self, name: &str, note: &str, thread: Option<Who>) -> Result<(), Stop> {
        if let Some((m, p, t)) = thread.filter(|who| !self.world().threads().contains(who)) {
            return Err(Stop(format!("no thread {m}/{p}/{t}")));
        }
        // What is changed by hand from now on comes after it.
        self.has_changed();
        self.delete_bookmark(name);
        let (step, at) = (self.world().steps_done(), self.steps());
        let after = self.bookmarks.partition_point(|b| b.at <= at);
        self.bookmarks.insert(after, Bookmark { name: name.into(), note: note.into(), thread, step, at });
        Ok(())
    }

    /// In the order of the history, those ahead too.
    pub fn bookmarks(&self) -> &[Bookmark] {
        &self.bookmarks
    }

    /// Goes there, back or on. False: there is none of this name.
    pub fn go_to_bookmark(&mut self, name: &str) -> Result<bool, Stop> {
        let at = self.bookmarks.iter().find(|b| b.name == name).map(|b| b.at);
        at.map_or(Ok(false), |at| self.goes_by_steps(at).map(|_| true))
    }

    /// False: there is none of this name.
    pub fn delete_bookmark(&mut self, name: &str) -> bool {
        let before = self.bookmarks.len();
        self.bookmarks.retain(|b| b.name != name);
        self.bookmarks.len() < before
    }
}
