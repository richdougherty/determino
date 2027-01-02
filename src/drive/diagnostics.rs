//! What a run that came to none of its points may have wrong: a name that nothing loaded has, or a thread that what is held
//! keeps from going on.

use super::exclusive::is_the_class;
use super::spins::is_short;
use super::*;
use crate::jvm::loaders::told;
use crate::jvm::{Class, Method};
use std::collections::BTreeSet;

/// Steps that have to do with the monitor of an object, which goes by its class.
const MONITORS: [&str; 7] = ["lock", "try lock", "unlock", "wait", "woken", "again", "notify"];

impl World {
    /// After a run that came to no point, each reason that shows: a point names a class, a method, a field or a line that
    /// nothing loaded has; or a thread that may go waits for what a held one has; or one waits for ever, or goes round without any
    /// effect. None of them has to be a mistake: a class can be loaded later.
    pub fn diagnostics(&self, run: &Run, ended: Ended, told: &Told) -> Vec<String> {
        if matches!(ended, Ended::At(..) | Ended::Time | Ended::Scripted(_) | Ended::Native(_)) {
            return vec![];
        }
        let is_long = ended == Ended::Long;
        let mut all: Vec<String> = run.points.iter().filter_map(|(_, p)| self.misses(p)).collect();
        let name = |(m, p, t): Who| self.own_name((m, p, t)).unwrap_or_else(|| Step::Thread(m, p, t).to_string());
        for w in self.waits() {
            let (Some(owner), Some(on)) = (w.owner, w.on) else { continue };
            if self.is_held(run, owner) && !self.is_held(run, w.who) {
                all.push(format!(
                    "{} is waiting for {on}, held by {}, which is not runnable",
                    name(w.who),
                    name(owner)
                ));
            }
        }
        if run.hold.is_empty() && run.only.is_empty() && run.hold_named.is_empty() {
            let waits = |(who, on)| {
                format!("{} is leaked: waiting on {on}, which is unreachable from any live thread", name(who))
            };
            // For them all of the heap is gone through.
            if !is_long || !is_short(told) {
                all.extend(self.leaked_threads().into_iter().map(waits));
            }
            all.extend(self.missed_notifications().iter().filter(|n| n.is_direct).map(|n| n.told()));
        }
        let jvms = self.machines.iter().flat_map(|m| &m.processes).filter_map(|p| p.jvm());
        all.extend(jvms.flat_map(|j| &j.libraries.absent).map(|file| {
            format!(
                "cannot load {file}: no script supplies this native library (the program got an UnsatisfiedLinkError)"
            )
        }));
        all.extend(self.exclusive_calls().iter().filter_map(|name| self.misses_call(name)));
        if is_long {
            all.extend(self.spinning(run, told));
        }
        let mut seen = BTreeSet::new();
        all.retain(|d| seen.insert(d.clone()));
        all
    }

    /// What of a name for [`World::detect_races_of_calls`] is nowhere. A method that a class inherits is there.
    fn misses_call(&self, wanted: &str) -> Option<String> {
        let jvms: Vec<&Jvm> = self.machines.iter().flat_map(|m| &m.processes).filter_map(|p| p.jvm()).collect();
        let (class, name, _) = parted(wanted);
        let is = |jvm: &Jvm, c: u32, wanted: &str| is_the_class(&jvm.classes[c as usize].name, wanted);
        let has = |jvm: &Jvm, m: &Method| {
            let above = |c: &Class| c.all.contains(&m.class);
            let all = || (0..).zip(&jvm.classes).filter(|(_, c)| above(c)).map(|(c, _)| c);
            parted(&m.name).1 == name && (is(jvm, m.class, class) || all().any(|c| is(jvm, c, class)))
        };
        let is_there = |jvm: &&Jvm| {
            (0..jvm.classes.len() as u32).any(|c| is(jvm, c, wanted)) || jvm.methods.iter().any(|m| has(jvm, m))
        };
        if jvms.iter().any(is_there) {
            return None;
        }
        misses_method(&jvms, wanted, None)
    }

    /// Is each thread that a point is for blocked by one that stands still, or by one that is blocked so itself? Only a
    /// monitor counts, or a class that is being initialized: whoever waits for a lock can be interrupted.
    pub(super) fn is_blocked(&self, run: &Run) -> bool {
        if run.points.is_empty() || run.points.iter().any(|p| p.0.is_empty()) {
            return false;
        }
        let waits = self.waits();
        let blocked = |who: &Who| {
            let mut who = *who;
            // A circle without a held thread has no end.
            for _ in 0..=waits.len() {
                if self.is_held(run, who) {
                    return true;
                }
                let of = waits.iter().find(|w| w.who == who && (w.state == ThreadState::Blocked || is_for_class(w)));
                let Some(owner) = of.and_then(|w| w.owner) else { return false };
                who = owner;
            }
            false
        };
        run.points.iter().flat_map(|p| &p.0).all(blocked)
    }

    fn is_held(&self, run: &Run, who: Who) -> bool {
        run.hold.contains(&who)
            || !run.only.is_empty() && !run.only.contains(&who)
            || !run.hold_named.is_empty() && self.own_name(who).is_some_and(|n| is_one_of(&n, &run.hold_named))
    }

    /// What of a point's name is nowhere, if something isn't.
    fn misses(&self, point: &Point) -> Option<String> {
        let jvms: Vec<&Jvm> = self.machines.iter().flat_map(|m| &m.processes).filter_map(|p| p.jvm()).collect();
        let (wanted, line) = match point {
            Point::Method(name) | Point::Returns(name) | Point::Instruction(name, _) => (name, None),
            Point::Line(name, line) => (name, Some(*line)),
            Point::CalledFrom(name, caller) => {
                let first = misses_method(&jvms, name, None);
                return first.or_else(|| misses_method(&jvms, caller, None));
            }
            Point::Place(name, kind) if MONITORS.contains(&&**kind) && misses_field(&jvms, name).is_some() => {
                return misses_class(&jvms, name)
            }
            Point::Place(name, _) => return misses_field(&jvms, name),
            Point::Blocks(name) if !name.is_empty() => return misses_class(&jvms, name),
            Point::DeadLocal(name) if !name.is_empty() => return misses_class(&jvms, name),
            Point::New(name) | Point::ThrowsOf(name) => return misses_class(&jvms, name.trim_end_matches("[]")),
            _ => return None,
        };
        // A line can be asked for in a whole class.
        if line.is_some() && !named(&jvms, wanted).is_empty() {
            return None;
        }
        misses_method(&jvms, wanted, line)
    }
}

/// A JVM calls a thread that waits for a class runnable.
fn is_for_class(w: &Waits) -> bool {
    w.state == ThreadState::Runnable && w.owner.is_some()
}

/// A class as whoever writes a point names it.
fn name_of(c: &Class) -> String {
    let name = told(&c.name);
    name.split(" of loader ").next().unwrap_or(&name).to_string()
}

fn named<'j>(jvms: &[&'j Jvm], wanted: &str) -> Vec<(&'j Jvm, u32)> {
    let wanted = wanted.replace('/', ".");
    let of = |jvm: &&'j Jvm| {
        let jvm: &'j Jvm = jvm;
        (0..)
            .zip(&jvm.classes)
            .filter(|(_, c)| is_class(&name_of(c), &wanted))
            .map(|(c, _)| (jvm, c))
            .collect::<Vec<_>>()
    };
    jvms.iter().flat_map(of).collect()
}

fn misses_class(jvms: &[&Jvm], wanted: &str) -> Option<String> {
    if !named(jvms, wanted).is_empty() {
        return None;
    }
    let simple = |name: &str| name.rsplit(['.', '/']).next().unwrap_or(name).to_string();
    // With its package if the point has that.
    let shown = |c: &Class| if wanted.contains(['.', '/']) { name_of(c) } else { simple(&name_of(c)) };
    let own = jvms.iter().flat_map(|j| &j.classes).filter(|c| c.element.is_none() && !c.is_hidden());
    let near = nearest(&wanted.replace('/', "."), own.map(shown));
    Some(format!("class {wanted} is not loaded{near}"))
}

fn misses_method(jvms: &[&Jvm], wanted: &str, line: Option<u16>) -> Option<String> {
    let (class, name, descriptor) = parted(wanted);
    let classes = named(jvms, class);
    if classes.is_empty() {
        return misses_class(jvms, class);
    }
    let of = |jvm: &'_ Jvm, c: u32| -> Vec<(String, String)> {
        let own = jvm.methods.iter().filter(|m| m.class == c && m.member.is_some());
        own.map(|m| (parted(&m.name).1.to_string(), parted(&m.name).2.to_string())).collect()
    };
    let there: Vec<(String, String)> =
        classes.iter().flat_map(|(jvm, c)| of(jvm, *c)).filter(|m| m.0 == name).collect();
    if there.iter().any(|m| descriptor.is_empty() || m.1 == descriptor) {
        return line.and_then(|line| misses_line(jvms, wanted, line));
    }
    if !there.is_empty() {
        let all: BTreeSet<String> = there.into_iter().map(|m| m.1).collect();
        let all = Vec::from_iter(all).join(", ");
        return Some(format!("{class} has no {name} with descriptor {descriptor}; found {all}"));
    }
    // One that a class above declares is called by that name.
    for (jvm, c) in &classes {
        for above in jvm.classes[*c as usize].all.iter().filter(|a| *a != c) {
            if of(jvm, *above).iter().any(|m| m.0 == name) {
                let above = name_of(&jvm.classes[*above as usize]);
                return Some(format!("{class} does not declare {name}; defined in {above}.{name}"));
            }
        }
    }
    let near = nearest(name, classes.iter().flat_map(|(jvm, c)| of(jvm, *c)).map(|m| m.0));
    Some(format!("{class} has no method {name}{near}"))
}

fn misses_line(jvms: &[&Jvm], wanted: &str, line: u16) -> Option<String> {
    let mut lines = vec![];
    for jvm in jvms {
        let is = |(_, m): &(u32, &Method)| m.member.is_some() && is_method(&m.name, wanted);
        lines.extend((0..).zip(&jvm.methods).filter(is).flat_map(|(m, _)| jvm.lines(m)).map(|l| l.1));
    }
    let (first, last) = (lines.iter().min()?, lines.iter().max()?);
    let there = (!lines.contains(&line))
        .then(|| format!("{wanted} has no code at line {line}; valid lines are {first} to {last}"));
    there
}

fn misses_field(jvms: &[&Jvm], wanted: &str) -> Option<String> {
    // Of one object, or an array's elements: nothing is known of the name.
    if wanted.contains(['@', '[']) {
        return None;
    }
    let (class, name) = wanted.rsplit_once('.')?;
    let classes = named(jvms, class);
    if classes.is_empty() {
        return misses_class(jvms, class);
    }
    let of = |(jvm, c): &(&Jvm, u32)| -> Vec<String> {
        let all = jvm.classes[*c as usize].all.iter().map(|a| &jvm.classes[*a as usize]);
        all.flat_map(|c| c.fields.iter().chain(c.statics.iter())).map(|f| f.name.clone()).collect()
    };
    let there: Vec<String> = classes.iter().flat_map(of).collect();
    (!there.iter().any(|f| f == name))
        .then(|| format!("{class} has no field {name}{}", nearest(name, there.into_iter())))
}

/// `: did you mean pay?`, if a name is there that is like the wanted one.
pub(super) fn nearest(wanted: &str, all: impl Iterator<Item = String>) -> String {
    let most = wanted.chars().count().div_ceil(4).min(4);
    let near = |name: String| Some((distance(wanted, &name, most)?, name));
    match all.filter_map(near).min() {
        Some((_, name)) => format!(": did you mean {name}?"),
        None => String::new(),
    }
}

/// How many letters are to be changed, put in or left out, whatever their case; none if it is more than so many.
fn distance(a: &str, b: &str, most: usize) -> Option<usize> {
    let of = |s: &str| s.to_lowercase().chars().collect::<Vec<_>>();
    let (a, b) = (of(a), of(b));
    if a.len().abs_diff(b.len()) > most {
        return None;
    }
    let mut row: Vec<usize> = (0..=b.len()).collect();
    for (i, x) in a.iter().enumerate() {
        let mut before = std::mem::replace(&mut row[0], i + 1);
        for (j, y) in b.iter().enumerate() {
            let changed = before + (x != y) as usize;
            before = row[j + 1];
            row[j + 1] = changed.min(before + 1).min(row[j] + 1);
        }
    }
    Some(row[b.len()]).filter(|n| *n <= most)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_name_that_is_nearly_right_is_found() {
        let near = |name: &str| nearest(name, ["markUsed", "isUsed", "redeem"].into_iter().map(String::from));
        assert_eq!(near("markUse"), ": did you mean markUsed?");
        assert_eq!(near("redem"), ": did you mean redeem?");
        assert_eq!(near("isused"), ": did you mean isUsed?");
        assert_eq!(near("transfer"), "");
    }
}
