//! Calls that come in pairs, such as `Pool.borrow` and `Pool.giveBack`: what was taken and not given back, and what was given back
//! twice. Which methods those are only the program's author knows, so whoever asks names them.

use super::{Origin, Point, Who};
use crate::drive::history::History;
use crate::guest::Stop;
use crate::jvm::heap::Serial;
use crate::jvm::link::types;
use crate::jvm::Jvm;
use crate::os::{Body, Process};
use crate::world::World;
use std::collections::BTreeMap;

const STATIC: u16 = 0x8;

/// One of the two calls, as it was made.
#[derive(Clone, PartialEq, Debug)]
pub struct PairedCall {
    pub thread: String,
    pub origin: Origin,
    /// Where the program called it, as `Desk.serve:12`.
    pub location: String,
}

/// A call without the other that belongs to it.
#[derive(Clone, PartialEq, Debug)]
pub struct UnpairedCall {
    /// What was taken: the object that the first method returned, or else that it was called on.
    pub object: String,
    /// The call of the first method, which nothing has undone so far; or of the second, with nothing to undo.
    pub call: PairedCall,
    pub is_release: bool,
    /// Of a call of the second method: the one before it that gave the object back already, if any did.
    pub earlier: Option<PairedCall>,
}

#[derive(Default)]
struct Object {
    name: String,
    held: Vec<(PairedCall, Depths)>,
    released: Option<PairedCall>,
    /// The last call that gave it back, also if there was nothing to undo.
    given: Option<(Who, Depths)>,
}

/// Where a call stands on its thread's stack, and where the calls of the same name stand that it was made from: overloads and overridden
/// methods that hand the same object on are one call, the outermost.
#[derive(Clone, Default)]
struct Depths {
    own: usize,
    outer: Vec<usize>,
}

impl Depths {
    fn of(process: &Process, jvm: &Jvm, t: u32) -> Depths {
        let Some(Body::Jvm(b)) = process.threads.get(t).map(|t| &t.body) else { return Depths::default() };
        let name = |method: u32| {
            let m = jvm.methods.get(method as usize)?;
            m.name.split('(').next()?.rsplit('.').next()
        };
        let own = b.frames.len().saturating_sub(1);
        let its = b.frames.last().and_then(|f| name(f.method));
        let outer = (0..own).filter(|n| its.is_some() && name(b.frames[*n].method) == its).collect();
        Depths { own, outer }
    }
}

/// The objects of a call, by their numbers, with what each is. 0: a static method without any.
fn objects_of(process: &Process, jvm: &Jvm, t: u32, returns: bool) -> Option<Vec<i64>> {
    let Body::Jvm(b) = &process.threads.get(t)?.body else { return None };
    let f = b.frames.last()?;
    let m = jvm.methods.get(f.method as usize)?;
    let takes = &m.name[m.name.find('(')?..];
    let gives = types(takes).1;
    let slot = |n: usize| b.slots.get(f.base as usize + n).copied().unwrap_or(0);
    let is_static = m.flags & STATIC != 0;
    let on = if is_static { 0 } else { slot(0) };
    if returns {
        return match gives.as_bytes().first()? {
            b'L' | b'[' => Some(*b.slots.last()?).filter(|r| *r != 0).map(|r| vec![r]),
            // As `tryAcquire`: it didn't.
            b'Z' if *b.slots.last()? == 0 => None,
            _ => Some(vec![on]),
        };
    }
    let (mut all, mut n) = (vec![], usize::from(!is_static));
    for one in types(takes).0 {
        if one.starts_with(['L', '[']) {
            all.push(slot(n));
        }
        n += if matches!(one, "J" | "D") { 2 } else { 1 };
    }
    // What is given back is likelier an argument than what it is given back to.
    all.push(on);
    Some(all)
}

impl History {
    /// The calls of `acquire` that no call of `release` has undone by now, and those of `release` that had nothing to undo; the first
    /// first. The two belong together by the object: what `acquire` returned, which `release` is called on or gets as an argument. If
    /// `acquire` returns none, it is the object that it was called on. One that returns null or false, or throws, took nothing.
    pub fn unpaired_calls(&self, acquire: &str, release: &str) -> Result<Vec<UnpairedCall>, Stop> {
        let points = [Point::Returns(acquire.into()), Point::Method(release.into())].map(|p| (vec![], p));
        let (until, mut all) = (self.steps(), self.clone());
        all.back_by(until)?;
        let mut objects: BTreeMap<((u32, u32), Option<Serial>), Object> = BTreeMap::new();
        let (mut found, mut acquired) = (vec![], false);
        all.for_each_hit(&points, &mut |world: &World, who: Who, point, step| {
            // Whoever stands there now hasn't done it.
            if step >= until {
                return;
            }
            let Some((process, jvm)) = world.process_of((who.0, who.1)).and_then(|p| Some((p, p.jvm()?))) else {
                return;
            };
            let Some(its) = objects_of(process, jvm, who.2, point == 0) else { return };
            let place = process.own_below(who.2, 1);
            let origin = Origin { who, step: step + 1, place, thread: process.thread_object(who.2) };
            let call = PairedCall {
                thread: world.own_name(who).unwrap_or_default(),
                origin,
                location: place.and_then(|at| process.place_shown(at)).unwrap_or_default(),
            };
            let key = |r: i64| ((who.0, who.1), jvm.serial(r));
            let depths = Depths::of(process, jvm, who.2);
            if point == 0 {
                acquired = true;
                let o = objects.entry(key(its[0])).or_default();
                if o.name.is_empty() {
                    o.name = if its[0] == 0 { acquire.into() } else { process.place(its[0] as u64) };
                }
                // The outer call returns what one within it has returned already.
                let within = |(c, d): &(PairedCall, Depths)| c.origin.who == who && d.outer.contains(&depths.own);
                o.held.pop_if(|last| within(last));
                o.held.push((call, depths));
                return;
            }
            let of = |holds: &dyn Fn(&Object) -> bool| {
                its.iter().map(|r| key(*r)).find(|k| objects.get(k).is_some_and(holds))
            };
            // The outer call has given it back.
            let is_within = |(by, d): &(Who, Depths)| *by == who && depths.outer.contains(&d.own);
            if of(&|o| o.given.as_ref().is_some_and(is_within)).is_some() {
                return;
            }
            if let Some(k) = of(&|o| !o.held.is_empty()) {
                let o = objects.get_mut(&k).expect("just found");
                // One of the same thread's, if it has any.
                let n = o.held.iter().rposition(|(h, _)| h.origin.who == who).unwrap_or(o.held.len() - 1);
                o.held.remove(n);
                o.released = Some(call);
                o.given = Some((who, depths));
                return;
            }
            let before = of(&|o| o.released.is_some()).map(|k| &objects[&k]);
            let object = match before {
                Some(o) => o.name.clone(),
                None => its.iter().find(|r| **r != 0).map_or(release.into(), |r| process.place(*r as u64)),
            };
            let earlier = before.and_then(|o| o.released.clone());
            let given = of(&|o| o.released.is_some()).or(its.iter().find(|r| **r != 0).map(|r| key(*r)));
            if let Some(k) = given {
                objects.entry(k).or_default().given = Some((who, depths));
            }
            found.push(UnpairedCall { object, call, is_release: true, earlier });
        })?;
        if !acquired {
            return Err(Stop(format!("no call of {acquire} has returned anything in the recorded history")));
        }
        for o in objects.into_values() {
            let name = o.name;
            found.extend(o.held.into_iter().map(|(call, _)| UnpairedCall {
                object: name.clone(),
                call,
                is_release: false,
                earlier: None,
            }));
        }
        found.sort_by_key(|c| c.call.origin.step);
        Ok(found)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::drive::{java_machine, started, Run};
    use crate::memory::Memory;

    #[test]
    fn calls_belong_together_by_the_object_that_the_first_gave() {
        let h = ran(&[]);
        let (steps, end) = (h.steps(), h.world().clone());
        let found = h.unpaired_calls("Lending$Shelf.borrow", "Lending$Shelf.giveBack").unwrap();
        let shown = |c: &PairedCall| (c.thread.clone(), c.location.clone());
        let at = |thread: &str, line: u32, method: &str| (thread.to_string(), format!("Lending.{method}:{line}"));
        assert_eq!(found.len(), 2, "{found:?}");
        assert!(found.iter().all(|c| c.object.starts_with("Lending$Book@")) && found[0].object != found[1].object);
        assert_eq!((shown(&found[0].call), found[0].is_release), (at("reader", 31, "forgets"), false));
        assert_eq!((shown(&found[1].call), found[1].is_release), (at("main", 42, "returnsTwice"), true));
        assert_eq!(found[1].earlier.as_ref().map(shown), Some(at("main", 41, "returnsTwice")));
        // With nothing returned, or true, it is the object that it was called on; false took nothing.
        let sat = h.unpaired_calls("Lending$Shelf.trySit", "Lending$Shelf.leave").unwrap();
        assert_eq!(sat.iter().map(|c| shown(&c.call)).collect::<Vec<_>>(), [at("main", 46, "sits")]);
        assert!(sat[0].object.starts_with("Lending$Shelf@"));
        let none = h.unpaired_calls("Lending$Shelf.lend", "Lending$Shelf.giveBack").unwrap_err();
        assert!(none.0.starts_with("no call of Lending$Shelf.lend"), "{none:?}");
        assert!(h.steps() == steps && *h.world() == end);
    }

    /// An overload that calls another, and a method that calls the one it overrides: one call each.
    #[test]
    fn calls_within_a_call_of_the_same_name_count_once() {
        let h = ran(&["overloads"]);
        let found = h.unpaired_calls("Lending$Counter.borrow", "Lending$Counter.giveBack").unwrap();
        let all: Vec<_> =
            found.iter().map(|c| (c.call.location.as_str(), c.earlier.as_ref().map(|e| e.location.as_str()))).collect();
        assert_eq!(all, [("Lending.overloads:90", None), ("Lending.overloads:93", Some("Lending.overloads:92"))]);
    }

    fn ran(arguments: &[&str]) -> History {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut machine = java_machine("m0", Memory::named("plain").unwrap(), &classes, "Lending").unwrap();
        machine.set_arguments(&arguments.iter().map(|a| a.to_string()).collect::<Vec<_>>());
        let mut world = World::default();
        world.add(started(machine).unwrap());
        let mut h = History::new(world);
        h.run(&Run::default()).unwrap();
        h
    }
}
