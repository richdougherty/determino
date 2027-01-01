//! The state of all threads now, and of the places that are asked for.

use super::{id, is_jdks};
use crate::drive::differs::shown_value;
use crate::drive::{Call, Value, Who};
use crate::world::{Step, World};
use serde::{Deserialize, Serialize};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Options {
    /// `shop.Till.total`, `shop.Till@4096.balance`, `int[3]@4096[1]`.
    #[serde(default)]
    places: Vec<String>,
}

#[derive(Serialize)]
pub(super) struct Snapshot {
    /// As [`World::steps_done`] counts.
    step: u64,
    threads: Vec<Thread>,
    places: Vec<Place>,
    /// Of each machine.
    output: Vec<String>,
}

#[derive(Serialize)]
struct Thread {
    thread: String,
    name: Option<String>,
    state: &'static str,
    /// The lock or the object that it waits for, and the thread that has it.
    #[serde(skip_serializing_if = "Option::is_none")]
    waits_on: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    owner: Option<String>,
    can_go: bool,
    /// None: it has ended.
    next_step: Option<String>,
    stack: Vec<Frame>,
}

#[derive(Serialize)]
struct Frame {
    location: String,
    is_jdk: bool,
    instruction: String,
    variables: Vec<Variable>,
}

#[derive(Serialize)]
struct Variable {
    name: String,
    value: String,
}

#[derive(Serialize)]
struct Place {
    name: String,
    /// None: no process has it yet.
    process: Option<String>,
    is_volatile: bool,
    value: Option<String>,
    threads: Vec<View>,
}

/// What a thread has of a place, if that isn't just what is in memory.
#[derive(Serialize)]
struct View {
    thread: String,
    may_load: Vec<String>,
    /// Its own stores that others can't see yet, the oldest first. None: the value isn't known yet.
    pending_stores: Vec<Option<String>>,
}

pub(super) fn of(w: &World, options: &Options) -> Snapshot {
    let waits = w.waits();
    let thread = |who: Who| {
        let mine = waits.iter().find(|w| w.who == who);
        let is_gone = w.is_gone(who);
        let next = || {
            let step = Step::Thread(who.0, who.1, who.2);
            let told = w.describe(step);
            told.strip_prefix(&format!("{step} ")).map_or(told.clone(), String::from)
        };
        Thread {
            thread: id(who),
            name: w.thread_name(who),
            state: mine.map_or(if is_gone { "TERMINATED" } else { "RUNNABLE" }, |w| w.state.name()),
            waits_on: mine.and_then(|w| w.on.clone()),
            owner: mine.and_then(|w| w.owner).map(id),
            can_go: w.can_go(who).unwrap_or(false),
            next_step: (!is_gone).then(next),
            // Without what the JVM does itself, which has no class.
            stack: w
                .calls(who)
                .into_iter()
                .filter(|c| !c.class.is_empty())
                .map(|c| frame(w, (who.0, who.1), c))
                .collect(),
        }
    };
    Snapshot {
        step: w.steps_done(),
        threads: w.threads().into_iter().map(thread).collect(),
        places: options.places.iter().flat_map(|name| places(w, name)).collect(),
        output: (0..w.machines.len() as u32).map(|m| w.console(m)).collect(),
    }
}

fn frame(w: &World, of: (u32, u32), c: Call) -> Frame {
    let method = format!("{}.{}", c.class, c.method);
    let variables =
        c.names.iter().zip(&c.values).map(|((name, _), v)| Variable { name: name.clone(), value: text(w, of, v) });
    Frame {
        is_jdk: is_jdks(&method),
        variables: variables.collect(),
        location: c.line.map_or(method.clone(), |l| format!("{method}:{l}")),
        instruction: c.instruction,
    }
}

/// The place of this name in each process that has it.
fn places(w: &World, name: &str) -> Vec<Place> {
    let mut all = vec![];
    for of in w.threads().into_iter().filter(|who| who.2 == 0).map(|who| (who.0, who.1)) {
        let Some(v) = address(w, of, name).and_then(|at| w.views(of, at)) else { continue };
        let texts = |all: &[Value]| all.iter().map(|v| text(w, of, v)).collect::<Vec<_>>();
        let differs = |t: &&crate::drive::views::View| !t.on_its_way.is_empty() || t.may_load != [v.in_memory];
        let view = |t: &crate::drive::views::View| View {
            thread: id(t.who),
            may_load: texts(&t.may_load),
            pending_stores: t.on_its_way.iter().map(|v| v.as_ref().map(|v| text(w, of, v))).collect(),
        };
        all.push(Place {
            process: Some(format!("{}/{}", of.0, of.1)),
            is_volatile: v.is_volatile,
            value: Some(text(w, of, &v.in_memory)),
            threads: v.threads.iter().filter(differs).map(view).collect(),
            name: v.name,
        });
    }
    if all.is_empty() {
        all.push(Place { name: name.into(), process: None, is_volatile: false, value: None, threads: vec![] });
    }
    all
}

fn address(w: &World, of: (u32, u32), name: &str) -> Option<u64> {
    let Some((_, rest)) = name.split_once('@') else { return w.address_of_static(of, name) };
    let (object, part) = rest.split_at(rest.find(|c: char| !c.is_ascii_digit())?);
    w.address_in(of, object.parse().ok()?, part.trim_matches(['.', '[', ']']))
}

fn text(w: &World, (m, p): (u32, u32), v: &Value) -> String {
    shown_value(&w.machines[m as usize].processes[p as usize], v)
}
