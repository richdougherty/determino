//! What differs outside a program's own memory: who owns a monitor, the files on a machine's disk, and its sockets.

use crate::disk::FileKind;
use crate::drive::files::FileState;
use crate::drive::sockets::SocketState;
use crate::net::sockets::State;
use crate::os::monitors::Owner;
use crate::os::Process;
use crate::world::World;
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet};

/// Something of a machine's that isn't as it was. `None`: it isn't there, or, of a monitor, nobody owns it.
#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct Changed<T> {
    pub machine: u32,
    /// The process, of a monitor.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub process: Option<u32>,
    /// As `java.lang.Object@4711`, `/data/journal` or `10.0.0.1:7000 -> 10.0.0.2:40000`.
    pub name: String,
    pub before: Option<T>,
    pub after: Option<T>,
    /// As `/data/journal = 12 bytes, 1 dirty page (was no such file)`.
    pub shown: String,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct Owned {
    /// A thread as `0/0/1`, or a virtual thread as `java.lang.VirtualThread@4711`.
    pub owner: String,
    pub entry_count: u32,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct FileThen {
    pub kind: &'static str,
    pub size: usize,
    pub mode: u32,
    /// How many of its pages aren't on the disk.
    pub dirty_pages: usize,
    /// Whether a power failure would leave it as it is.
    pub is_durable: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct SocketThen {
    pub state: &'static str,
    /// Bytes that arrived and that the program hasn't read.
    pub recv_buffered: usize,
    /// Bytes that the program wrote and that haven't arrived at the other end.
    pub send_pending: usize,
    /// Of a listener: connections that wait to be accepted.
    pub accept_queue: usize,
    pub fin_received: bool,
}

/// `name = after (was before)`.
fn line(name: &str, after: &str, before: &str) -> String {
    format!("{name} = {after} (was {before})")
}

pub(super) fn monitors(of: (u32, u32), old: &Process, new: &Process) -> Vec<Changed<Owned>> {
    let is_in = |p: &Process, a: u64| {
        let (owner, entry_count) = *p.monitors.locks.get(&a)?;
        Some(Owned { owner: named(of, p, owner), entry_count })
    };
    let shown = |o: &Option<Owned>| match o {
        None => "not owned".to_string(),
        Some(o) if o.entry_count == 1 => format!("owned by {}", o.owner),
        Some(o) => format!("owned by {}, entry count {}", o.owner, o.entry_count),
    };
    let all: BTreeSet<u64> = old.monitors.locks.keys().chain(new.monitors.locks.keys()).copied().collect();
    let changed = |a: u64| {
        let (before, after) = (is_in(old, a), is_in(new, a));
        let name = new.place(a);
        let shown = line(&name, &shown(&after), &shown(&before));
        (before != after).then_some(Changed { machine: of.0, process: Some(of.1), name, before, after, shown })
    };
    all.into_iter().filter_map(changed).collect()
}

fn named(of: (u32, u32), p: &Process, owner: Owner) -> String {
    match owner.0 {
        t if t < 0 => p.place(-t as u64),
        t => format!("{}/{}/{t}", of.0, of.1),
    }
}

/// Files whose contents, size, mode, dirty pages or safety from a power failure differ. Not when only the time of the last change does.
pub(super) fn files(m: u32, old: &World, new: &World) -> Vec<Changed<FileThen>> {
    let all = |w: &World| -> BTreeMap<String, FileState> {
        let all = w.list_files(m, "").unwrap_or_default().into_iter();
        all.filter(|f| !f.is_unlinked).map(|f| (f.path.clone(), f)).collect()
    };
    let then = |f: &FileState| FileThen {
        kind: f.kind,
        size: f.size,
        mode: f.mode,
        dirty_pages: f.dirty_pages.len(),
        is_durable: f.is_durable,
    };
    let what = |w: &World, f: &FileState| w.machines[m as usize].disk.nodes[&f.inode].what.clone();
    let shown = |f: &Option<FileThen>| match f {
        None => "no such file".to_string(),
        Some(f) if f.kind == "directory" => format!("directory{}", if f.is_durable { "" } else { ", not durable" }),
        Some(f) => {
            let mut said = format!("{} byte{}", f.size, if f.size == 1 { "" } else { "s" });
            if f.dirty_pages > 0 {
                said += &format!(", {} dirty page{}", f.dirty_pages, if f.dirty_pages == 1 { "" } else { "s" });
            } else if !f.is_durable {
                said += ", not durable";
            }
            said
        }
    };
    let mut changed = vec![];
    let mut add = |name: String, before: Option<FileThen>, after: Option<FileThen>| {
        let (is, was) = (shown(&after), shown(&before));
        // The size may be the same and the bytes others.
        let shown = if is == was { format!("{name} = {is}, changed") } else { line(&name, &is, &was) };
        changed.push(Changed { machine: m, process: None, name, before, after, shown });
    };
    let mut were = all(old);
    for (path, f) in all(new) {
        let after = then(&f);
        let Some(was) = were.remove(&path) else {
            add(path, None, Some(after));
            continue;
        };
        let before = then(&was);
        let is_other = match (what(old, &was), what(new, &f)) {
            (FileKind::File(a), FileKind::File(b)) => a != b,
            _ => false,
        };
        if is_other || before != after {
            add(path, Some(before), Some(after));
        }
    }
    for (path, f) in were {
        add(path, Some(then(&f)), None);
    }
    changed.sort_by(|a, b| a.name.cmp(&b.name));
    changed
}

pub(super) fn sockets(old: &World, new: &World) -> Vec<Changed<SocketThen>> {
    let by_number =
        |w: &World| -> BTreeMap<_, _> { w.socket_states().into_iter().map(|s| ((s.machine, s.number), s)).collect() };
    let (mut were, are) = (by_number(old), by_number(new));
    let then = |s: &SocketState| SocketThen {
        state: match s.state {
            State::New => "new",
            State::Listening => "listening",
            State::Connecting => "connecting",
            State::Connected => "connected",
            State::Over => "reset",
        },
        recv_buffered: s.unread,
        send_pending: s.unsent,
        accept_queue: s.accept_queue,
        fin_received: s.ended,
    };
    let shown = |s: &Option<SocketThen>| {
        let Some(s) = s else { return "no socket".to_string() };
        let mut said = s.state.to_string();
        for (n, what) in [
            (s.accept_queue, "in the accept queue"),
            (s.recv_buffered, "bytes in receive buffer"),
            (s.send_pending, "bytes in send buffer or in flight"),
        ] {
            if n > 0 {
                said += &format!(", {n} {what}");
            }
        }
        if s.fin_received {
            said += ", FIN received";
        }
        said
    };
    let name = |s: &SocketState| match s.remote {
        Some(to) => format!("{} -> {to}", s.local),
        None => s.local.to_string(),
    };
    let mut all = vec![];
    let mut add = |of: &SocketState, before: Option<SocketThen>, after: Option<SocketThen>| {
        if before != after {
            let name = name(of);
            let shown = line(&name, &shown(&after), &shown(&before));
            all.push(Changed { machine: of.machine, process: of.process, name, before, after, shown });
        }
    };
    for (n, s) in are {
        add(&s, were.remove(&n).map(|w| then(&w)), Some(then(&s)));
    }
    for s in were.values() {
        add(s, Some(then(s)), None);
    }
    all
}
