//! One place in memory as each thread has it: what is there for all, what a thread's next load of it may give, and which
//! stores to it are still on their way. It asks the memory's model itself, on a copy, so it says what a step could do and
//! has no rules of its own.

use crate::drive::Who;
use crate::drive::{read, Value};
use crate::memory::Order;
use crate::world::World;

/// A field or an element.
#[derive(Clone, PartialEq, Debug)]
pub struct Views {
    /// `Box.ready`, `Box@4096.value`, `int[3]@4096[1]`.
    pub name: String,
    /// Where its first byte is.
    pub address: u64,
    pub is_volatile: bool,
    /// What whoever comes now, and has seen nothing, finds there.
    pub in_memory: Value,
    pub threads: Vec<View>,
}

/// What one thread has of it.
#[derive(Clone, PartialEq, Debug)]
pub struct View {
    pub who: Who,
    /// What its next load may give, the newest first and each once. The load is as a field's of its kind, a plain or a volatile one,
    /// with an address that the thread has long known. None: it has to wait for its own stores.
    pub may_load: Vec<Value>,
    /// Its own stores to it that others can't see yet, the oldest first. None: what it will store isn't known yet.
    pub on_its_way: Vec<Option<Value>>,
}

impl World {
    /// Where a static field is, `Class.field`. None: there is no such class yet, or no such field.
    pub fn address_of_static(&self, of: (u32, u32), name: &str) -> Option<u64> {
        self.static_at(of, name).map(|f| f.1)
    }

    /// Where the field of an object is, that of the nearest class that has one of this name; or an array's element.
    pub fn address_in(&self, (m, p): (u32, u32), object: i64, part: &str) -> Option<u64> {
        self.jvm(m, p)?.address_in(object, part)
    }

    /// How each thread of the process has what is at an address. None: no field and no element is there.
    pub fn views(&self, (m, p): (u32, u32), at: u64) -> Option<Views> {
        let process = self.machines.get(m as usize)?.processes.get(p as usize)?;
        let (memory, jvm) = (&process.memory, process.jvm()?);
        let place = jvm.typed(at)?;
        let (at, size) = (place.at, place.each.size());
        let order = if place.is_volatile { Order::Volatile } else { Order::Plain };
        let value = |v: i64| read(place.each, &place.descriptor, place.each.loaded(v));
        let threads = (0..process.threads.len() as u32).filter(|t| !process.threads[*t as usize].gone);
        let view = |t| View {
            who: (m, p, t),
            may_load: memory.may_load(t, at, size, order, place.base).into_iter().map(value).collect(),
            on_its_way: memory.on_its_way(t, at, size).into_iter().map(|v| v.map(value)).collect(),
        };
        let threads = threads.map(view).collect();
        Some(Views {
            name: place.name,
            address: at,
            is_volatile: place.is_volatile,
            in_memory: value(memory.at(at, size)),
            threads,
        })
    }

    /// Those that the threads of a process may see differently now, by address: one has a store there that others can't
    /// see, or may still load an older value.
    ///
    /// With a large program they are hundreds of thousands, as the JVM's own threads have looked at little. So there can be a
    /// `limit`: those with the highest addresses, which are of the newest objects. And `include_jdk`: also what is the JDK's.
    pub fn pending_views(&self, of: (u32, u32), limit: usize, include_jdk: bool) -> Vec<Views> {
        let process = self.machines.get(of.0 as usize).and_then(|m| m.processes.get(of.1 as usize));
        let mut out: Vec<Views> = vec![];
        for at in process.map(|p| p.memory.pending_places()).unwrap_or_default().into_iter().rev() {
            if out.len() >= limit {
                break;
            }
            if !include_jdk && process.and_then(|p| p.jvm()).is_none_or(|j| j.is_the_jdks(at)) {
                continue;
            }
            let Some(v) = self.views(of, at) else { continue };
            let differs = |t: &View| !t.on_its_way.is_empty() || t.may_load.iter().any(|x| *x != v.in_memory);
            if out.last().is_none_or(|last| last.address != v.address) && v.threads.iter().any(differs) {
                out.push(v);
            }
        }
        out.reverse();
        out
    }
}
