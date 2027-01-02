//! What is said to each command, by its set and its number in the JDWP specification.

use super::values::{methods_of, methods_of_lambda, size};
use super::wire::{In, Out, Refused};
use super::wire::{
    ABSENT, NOT_HERE, NOT_READY, NOT_STOPPED, NO_ARRAY, NO_OBJECT, NO_SLOT, NO_TEXT, PAST_ITS_END, WRONG,
};
use super::Debugger;
use crate::drive::On;
use crate::jvm::classfile::{ClassFile, Code, Member};
use crate::jvm::heap::Kind;
use crate::jvm::loaders::{of_element, plain};
use std::collections::BTreeSet;

type Answer = Result<Out, Refused>;

const SYNTHETIC: u16 = 0x1000;

/// A flag of the protocol's: the JVM's own have no such bit.
fn flags(m: &Member) -> i32 {
    m.flags as i32 | if m.flags & SYNTHETIC != 0 { 0xf000_0000_u32 as i32 } else { 0 }
}

fn generic(file: &ClassFile, signature: u16) -> &str {
    file.text(signature).unwrap_or("")
}

impl Debugger {
    pub(super) fn answer(&mut self, what: (u8, u8), data: &mut In) -> Answer {
        match what.0 {
            1 => self.of_the_jvm(what.1, data),
            2 => self.of_a_type(what.1, data),
            3 => self.of_a_class(what.1, data),
            4 if what.1 == 1 => {
                let (c, length) = (self.class_of(data.long()?)?, data.count()?);
                let made = self.world.makes_array(self.of, c, length as u32).map_err(|_| WRONG)?;
                Ok(out(|o| self.object_told(made, o)))
            }
            5 if what.1 == 1 => {
                self.class_of(data.long()?)?;
                self.calls(On::Nothing, false, data)
            }
            6 => self.of_a_method(what.1, data),
            9 => self.of_an_object(what.1, data),
            10 if what.1 == 1 => {
                let id = data.long()?;
                self.object_class(id)?;
                let text = self.text(id).ok_or(NO_TEXT)?;
                Ok(out(|o| o.text(&text).end()))
            }
            11 => self.of_a_thread(what.1, data),
            12 => self.of_a_group(what.1, data),
            13 => self.of_an_array(what.1, data),
            14 if what.1 == 1 => self.seen_by_loader(data),
            15 => match what.1 {
                1 => self.wishes_for(data),
                2 => {
                    let (_, id) = (data.byte()?, data.int()?);
                    self.wishes.retain(|w| w.id != id);
                    Ok(Out::default())
                }
                3 => {
                    self.wishes.retain(|w| w.kind != super::BREAKPOINT);
                    Ok(Out::default())
                }
                _ => Err(NOT_HERE),
            },
            16 if what.1 == 4 => self.takes_back_calls(data),
            16 => self.of_a_frame(what.1, data),
            17 if what.1 == 1 => {
                let id = data.long()?;
                let c = self.class_of_object(id)?;
                Ok(out(|o| o.byte(self.class_kind(c)).long(c as i64 + 1).end()))
            }
            18 => self.of_a_module(what.1, data),
            _ => Err(NOT_HERE),
        }
    }

    fn of_the_jvm(&mut self, what: u8, data: &mut In) -> Answer {
        let mut o = Out::default();
        match what {
            1 => {
                let java = self.jvm().version.0 as i32;
                let [build, _] = &self.jvm().build;
                o.text(&format!(
                    "determino {}, an emulated JVM that runs the classes of JDK {build}",
                    env!("CARGO_PKG_VERSION")
                ));
                o.int(java).int(0).text(build).text("determino");
            }
            2 => {
                let wanted = data.text()?;
                let all: Vec<u32> = self.classes().filter(|c| self.signature(*c) == wanted).collect();
                o.count(all.len());
                for c in all {
                    o.byte(self.class_kind(c)).long(c as i64 + 1).int(self.class_status(c));
                }
            }
            3 | 20 => {
                let all: Vec<u32> = self.classes().collect();
                o.count(all.len());
                for c in all {
                    o.byte(self.class_kind(c)).long(c as i64 + 1).text(&self.signature(c));
                    if what == 20 {
                        let file = self.class(c).file.as_ref();
                        o.text(file.map_or("", |f| generic(f, f.signature)));
                    }
                    o.int(self.class_status(c));
                }
            }
            4 => {
                let mut all: Vec<i64> = self.jvm_threads().map(|t| self.thread_number(t.0)).collect();
                all.dedup();
                o.count(all.len());
                all.into_iter().for_each(|t| o.long(t).end());
            }
            5 => {
                let mut all: Vec<i64> = self.groups().into_iter().filter(|g| self.named(*g, "parent") == 0).collect();
                all.dedup();
                o.count(all.len());
                all.into_iter().for_each(|g| o.long(g).end());
            }
            6 => self.detach(),
            7 => (0..5).for_each(|_| o.int(8).end()),
            8 => self.holds_all(),
            9 => {
                let all: Vec<u32> = self.held.keys().copied().collect();
                all.into_iter().for_each(|t| self.lets_go(t));
                self.goes = true;
            }
            10 => {
                self.exits_with = Some(data.int()?);
                (self.left, self.ended) = (true, true);
            }
            11 => {
                let text = data.text()?;
                let made = self.world.makes_text(self.of, &text).map_err(|_| Refused(112))?;
                o.long(made);
            }
            12 => [true; 7].iter().for_each(|b| o.truth(*b).end()),
            13 => {
                let path = |p: &str| p.split(':').map(String::from).collect::<Vec<_>>();
                let ours = path(&self.jvm().class_path);
                o.text(&self.jvm().directory).count(ours.len());
                ours.iter().for_each(|p| o.text(p).end());
                o.count(0);
            }
            // Objects stay where they are until a collection: nothing has to be kept or let go.
            14 => {}
            // They are sent after the answer to 16.
            15 => self.kept = Some(self.kept.take().unwrap_or_default()),
            16 => {}
            17 => {
                // All but adding methods to classes or changing them in other ways than their code, and the languages of other
                // sources.
                let can = |n: usize| matches!(n, 1..=8 | 11..=14 | 16..=18 | 20..=21);
                (1..=32).for_each(|n| o.truth(can(n)).end());
            }
            18 => self.changes_classes(data)?,
            19 => return Err(NOT_HERE),
            22 => {
                let module = self.jvm().class_names.get("java/lang/Module").copied();
                let all: Vec<i64> = module.map_or(vec![], |c| self.instances(c).collect());
                o.count(all.len());
                all.into_iter().for_each(|m| o.long(m).end());
            }
            21 => {
                let n = data.count()?;
                let all: Vec<u32> = (0..n).map(|_| self.class_of(data.long()?)).collect::<Result<_, _>>()?;
                o.count(n);
                let count = |c: u32| self.instances(c).count();
                all.into_iter().for_each(|c| o.long(count(c) as i64).end());
            }
            _ => return Err(NOT_HERE),
        }
        Ok(o)
    }

    fn of_a_type(&mut self, what: u8, data: &mut In) -> Answer {
        let c = self.class_of(data.long()?)?;
        let k = self.class(c);
        let file = k.file.as_ref();
        let mut o = Out::default();
        match what {
            1 | 13 => {
                o.text(&self.signature(c));
                if what == 13 {
                    o.text(file.map_or("", |f| generic(f, f.signature)));
                }
            }
            2 => o.long(self.jvm().loader_told(c)).end(),
            3 => o.int(file.and_then(|f| f.inner_flags).unwrap_or(k.flags) as i32).end(),
            4 | 14 => {
                let fields = file.map_or(&[][..], |f| &f.fields);
                o.count(fields.len());
                for (i, f) in fields.iter().enumerate() {
                    o.long(Self::field_number(c, i)).text(&f.name).text(&plain(&f.descriptor));
                    if what == 14 {
                        o.text(generic(file.expect("it has fields"), f.signature));
                    }
                    o.int(flags(f));
                }
            }
            5 | 15 => {
                if file.is_none() {
                    let all = methods_of_lambda(self.jvm(), c);
                    o.count(all.len());
                    for (m, name, descriptor) in all {
                        o.long(m as i64 + 1).text(name).text(descriptor);
                        if what == 15 {
                            o.text("");
                        }
                        o.int(1);
                    }
                    return Ok(o);
                }
                let all = methods_of(self.jvm(), c);
                o.count(all.len());
                for (i, m) in all {
                    let file = file.expect("it has methods");
                    let member = &file.methods[i];
                    o.long(m as i64 + 1).text(&member.name).text(&plain(&member.descriptor));
                    if what == 15 {
                        o.text(generic(file, member.signature));
                    }
                    o.int(flags(member));
                }
            }
            6 => {
                let fields: Vec<_> =
                    (0..data.count()?).map(|_| self.static_field_in(c, data.long()?)).collect::<Result<_, _>>()?;
                o.count(fields.len());
                for (class, f) in fields {
                    let at = self.class(class).statics_at;
                    let v = if at == 0 { 0 } else { self.at(at + f.at as u64, &f.descriptor) };
                    self.value_told(&f.descriptor, v, &mut o);
                }
            }
            7 => o.text(file.and_then(|f| f.source.as_deref()).ok_or(ABSENT)?).end(),
            8 => {
                let name = plain(&k.name) + "$";
                let is = |c: &u32| plain(&self.class(*c).name).strip_prefix(&name).is_some_and(|n| !n.contains('$'));
                let all: Vec<u32> = self.classes().filter(is).collect();
                o.count(all.len());
                all.into_iter().for_each(|c| o.byte(self.class_kind(c)).long(c as i64 + 1).end());
            }
            9 => o.int(self.class_status(c)).end(),
            10 => {
                o.count(k.interfaces.len());
                k.interfaces.iter().for_each(|i| o.long(*i as i64 + 1).end());
            }
            11 => {
                o.long(Self::class_object(c));
            }
            12 => return Err(ABSENT),
            16 => {
                let most = data.count()?;
                let all: Vec<i64> = self.instances(c).take(if most == 0 { usize::MAX } else { most }).collect();
                o.count(all.len());
                all.into_iter().for_each(|x| self.object_told(x, &mut o));
            }
            17 => o.int(file.ok_or(ABSENT)?.version as i32).int(0).end(),
            18 => {
                let bytes = file.ok_or(ABSENT)?.constant_pool();
                o.count(file.ok_or(ABSENT)?.consts.len()).count(bytes.len());
                o.0.extend(bytes);
            }
            19 => {
                let named = self.jvm().module_told(c);
                let loader = self.jvm().loader_told(c);
                o.long(if named != 0 { named } else { self.named(loader, "unnamedModule") });
            }
            _ => return Err(NOT_HERE),
        }
        Ok(o)
    }

    fn of_a_class(&mut self, what: u8, data: &mut In) -> Answer {
        let c = self.class_of(data.long()?)?;
        match what {
            1 => {
                let above = self.class(c).above.filter(|_| self.class_kind(c) != 2);
                Ok(out(|o| o.long(above.map_or(0, |a| a as i64 + 1)).end()))
            }
            2 => {
                for _ in 0..data.count()? {
                    let (class, f) = self.static_field_in(c, data.long()?)?;
                    let v = self.given_for(&f.descriptor, data)?;
                    let at = self.class(class).statics_at;
                    if at == 0 {
                        return Err(NOT_READY);
                    }
                    self.puts(at + f.at as u64, &f.descriptor, v);
                }
                Ok(Out::default())
            }
            3 => self.calls(On::Nothing, false, data),
            4 => self.calls(On::New(c), false, data),
            _ => Err(NOT_HERE),
        }
    }

    fn of_a_method(&mut self, what: u8, data: &mut In) -> Answer {
        self.class_of(data.long()?)?;
        let id = self.method_of(data.long()?)?;
        let m = &self.jvm().methods[id as usize];
        let file = self.class(m.class).file.as_ref();
        let code = self.jvm().member_of(m).and_then(|m| m.code.as_ref());
        let mut o = Out::default();
        match what {
            1 => {
                const NATIVE: u16 = 0x100;
                if m.flags & NATIVE != 0 {
                    o.long(-1).long(-1).count(0);
                    return Ok(o);
                }
                let Some(code) = code else {
                    // The JVM made it, and it has no lines.
                    o.long(0).long(0).count(0);
                    return Ok(o);
                };
                o.long(0).long(code.bytes.len() as i64 - 1).count(code.lines.len());
                code.lines.iter().for_each(|(at, line)| o.long(*at as i64).int(*line as i32).end());
            }
            2 | 5 => {
                let (code, file) = code.zip(file).filter(|c| !c.0.names.is_empty()).ok_or(ABSENT)?;
                o.count(m.arguments as usize).count(code.names.len());
                for [from, n, name, descriptor, slot] in &code.names {
                    let text = |i: &u16| file.text(*i).unwrap_or("");
                    o.long(*from as i64).text(text(name)).text(&plain(text(descriptor)));
                    if what == 5 {
                        o.text("");
                    }
                    o.int(*n as i32).int(*slot as i32);
                }
            }
            3 => {
                let bytes = code.map_or(&[][..], |c: &Code| &c.bytes);
                o.count(bytes.len());
                o.0.extend(bytes);
            }
            4 => o.truth(self.class(m.class).now.is_some()).end(),
            _ => return Err(NOT_HERE),
        }
        Ok(o)
    }

    fn of_an_object(&mut self, what: u8, data: &mut In) -> Answer {
        let id = data.long()?;
        let class = self.object_class(id);
        // 0: nobody has needed it yet, and who only looks doesn't.
        let id = match what {
            3 | 6 | 7 => self.made(id)?,
            _ => self.is_at(id).ok().flatten().unwrap_or(0),
        };
        let mut o = Out::default();
        match what {
            1 => {
                let c = class?;
                o.byte(self.class_kind(c)).long(c as i64 + 1);
            }
            2 => {
                let c = class?;
                let n = data.count()?;
                o.count(n);
                for _ in 0..n {
                    let f = self.field_in(c, data.long()?)?;
                    let v = if id == 0 { 0 } else { self.at(id as u64 + f.at as u64, &f.descriptor) };
                    self.value_told(&f.descriptor, v, &mut o);
                }
            }
            3 => {
                let c = class?;
                for _ in 0..data.count()? {
                    let f = self.field_in(c, data.long()?)?;
                    let v = self.given_for(&f.descriptor, data)?;
                    self.puts(id as u64 + f.at as u64, &f.descriptor, v);
                }
            }
            5 => {
                class?;
                let monitors = &self.process().monitors;
                let whose = |t: i64| u32::try_from(t).map_or(t, |t| self.thread_number(t));
                let (owner, times) = monitors.locks.get(&(id as u64)).map_or((0, 0), |l| (whose(l.0 .0), l.1));
                let waiting = monitors.waiting.get(&(id as u64)).map_or(&[][..], |w| w);
                let waiting: Vec<i64> = waiting.iter().map(|w| whose(w.who.0)).collect();
                o.long(owner).int(times as i32).count(waiting.len());
                waiting.into_iter().for_each(|t| o.long(t).end());
            }
            6 => {
                class?;
                return self.calls(On::Object(id), true, data);
            }
            7 => {
                class?;
                *self.jvm_mut().kept_for_debugger.entry(id).or_default() += 1;
            }
            8 => {
                let all = &mut self.jvm_mut().kept_for_debugger;
                if let Some(times) = all.get_mut(&id) {
                    *times -= 1;
                    if *times == 0 {
                        all.remove(&id);
                    }
                }
            }
            9 => o.truth(class.is_err()).end(),
            10 => {
                class?;
                let most = data.count()?;
                let mut all = vec![];
                let to_it = if id == 0 { vec![] } else { self.world.references_to(self.of, id, usize::MAX) };
                for at in to_it {
                    let Ok(holder) = self.jvm().object(at as i64) else { continue };
                    // A static field is in its class.
                    let holder = match holder.kind {
                        Kind::Statics => self.class(holder.class).mirror,
                        Kind::Instance
                        | Kind::Array(_)
                        | Kind::Lambda(_)
                        | Kind::Mirror(_)
                        | Kind::Raw
                        | Kind::Bytes(_) => holder.at as i64,
                    };
                    if holder != 0 && !all.contains(&holder) {
                        all.push(holder);
                    }
                }
                all.truncate(if most == 0 { usize::MAX } else { most });
                o.count(all.len());
                all.into_iter().for_each(|x| self.object_told(x, &mut o));
            }
            _ => return Err(NOT_HERE),
        }
        Ok(o)
    }

    fn of_a_thread(&mut self, what: u8, data: &mut In) -> Answer {
        let id = data.long()?;
        let there = self.thread_of(id);
        let mut o = Out::default();
        // Of one that has ended there are these still.
        match what {
            1 => return Ok(out(|o| o.text(&self.text(self.named(id, "name")).unwrap_or_default()).end())),
            4 if there.is_err() => return Ok(out(|o| o.int(0).int(0).end())),
            _ => {}
        }
        let t = there?;
        match what {
            2 => self.holds(t),
            3 => self.lets_go(t),
            4 => {
                let status = self.process().status_of(self.jvm(), self.thread(t).expect("it is there"));
                let word = match status {
                    s if s & 0x400 != 0 => 3,
                    s if s & 0x40 != 0 => 2,
                    s if s & 0x300 != 0 => 4,
                    _ => 1,
                };
                o.int(word).int(!self.goes as i32);
            }
            5 => o.long(self.group_of(t)).end(),
            6 => {
                let (from, count) = (data.count()?, data.int()?);
                let all = self.frames(t);
                let count = usize::try_from(count).unwrap_or(all.len().saturating_sub(from));
                let some = all.get(from..from + count).ok_or(PAST_ITS_END)?;
                o.count(some.len());
                for f in some {
                    o.long(f.frame as i64);
                    self.place_told(f, &mut o);
                }
            }
            7 => o.count(self.frames(t).len()).end(),
            8 | 13 => {
                let thread = self.thread(t).expect("it is there");
                let ahead = thread.monitor_ahead(self.jvm());
                let frames = self.frames(t);
                // The innermost call's first, and those of one call in the order in which it took them.
                let mut all: Vec<_> = thread.locked.iter().filter(|l| l.1 != ahead).collect();
                all.sort_by_key(|l| std::cmp::Reverse(l.0));
                o.count(all.len());
                for (frame, monitor) in all {
                    self.object_told(*monitor, &mut o);
                    if what == 13 {
                        o.int(frames.iter().position(|f| f.frame == *frame as usize).map_or(-1, |n| n as i32));
                    }
                }
            }
            9 => {
                let ahead = self.thread(t).expect("it is there").monitor_ahead(self.jvm());
                self.object_told(ahead, &mut o);
            }
            10 => {
                let error = data.long()?;
                if !self.is_of(error, "Ljava/lang/Throwable;")? {
                    return Err(NO_OBJECT);
                }
                self.process_mut().is_stopped_with(t, error);
            }
            11 => self.process_mut().is_interrupted(t),
            14 => self.returns_early(t, data)?,
            12 => o.int(self.held.get(&t).copied().unwrap_or(0)).end(),
            15 => o.truth(self.thread(t).is_some_and(|t| t.current != t.object && t.current != 0)).end(),
            _ => return Err(NOT_HERE),
        }
        Ok(o)
    }

    fn group_of(&self, t: u32) -> i64 {
        self.thread(t).map_or(0, |t| self.process().held(self.jvm(), t.object, "group"))
    }

    /// Those that a thread is in, and those that they are in.
    fn groups(&self) -> BTreeSet<i64> {
        let mut all = BTreeSet::new();
        for (t, _) in self.jvm_threads() {
            let mut g = self.group_of(t);
            while g != 0 && all.insert(g) {
                g = self.named(g, "parent");
            }
        }
        all
    }

    fn of_a_group(&mut self, what: u8, data: &mut In) -> Answer {
        let id = data.long()?;
        self.object_class(id)?;
        let mut o = Out::default();
        match what {
            1 => o.text(&self.text(self.named(id, "name")).unwrap_or_default()).end(),
            2 => o.long(self.named(id, "parent")).end(),
            3 => {
                let threads = self.jvm_threads().filter(|t| self.group_of(t.0) == id);
                let threads: Vec<i64> = threads.map(|t| self.thread_number(t.0)).collect();
                let within: Vec<i64> = self.groups().into_iter().filter(|g| self.named(*g, "parent") == id).collect();
                for all in [threads, within] {
                    o.count(all.len());
                    all.into_iter().for_each(|x| o.long(x).end());
                }
            }
            _ => return Err(NOT_HERE),
        }
        Ok(o)
    }

    fn of_an_array(&mut self, what: u8, data: &mut In) -> Answer {
        let id = data.long()?;
        let c = self.object_class(id)?;
        let Ok(length) = self.jvm().length(id) else { return Err(NO_ARRAY) };
        let element = self.class(c).element.clone().ok_or(NO_ARRAY)?;
        let letter = element.as_bytes()[0];
        let each = self.class(c).each.size() as u64;
        let first = self.jvm().bytes_of(id);
        let mut o = Out::default();
        if what == 1 {
            o.int(length as i32);
            return Ok(o);
        }
        let (from, count) = (data.count()?, data.count()?);
        if (from + count) as i64 > length {
            return Err(PAST_ITS_END);
        }
        let place = |i: usize| first + (from + i) as u64 * each;
        match what {
            2 => {
                let is_object = matches!(letter, b'L' | b'[');
                o.byte(letter).count(count);
                for i in 0..count {
                    let v = self.at(place(i), &element);
                    if is_object {
                        self.object_told(v, &mut o);
                    } else {
                        Self::bare(letter, v, &mut o);
                    }
                }
            }
            3 => {
                for i in 0..count {
                    let v = self.given_for(&element, data)?;
                    self.puts(place(i), &element, v);
                }
            }
            _ => return Err(NOT_HERE),
        }
        Ok(o)
    }

    fn of_a_frame(&mut self, what: u8, data: &mut In) -> Answer {
        let t = self.thread_of(data.long()?)?;
        if !self.stands(t) {
            return Err(NOT_STOPPED);
        }
        let f = self.frame(t, data.long()?)?;
        let m = &self.jvm().methods[f.method as usize];
        let locals = m.locals as usize;
        let base = self.thread(t).expect("it is there").frames[f.frame].base as usize;
        let slot = |n: usize| self.thread(t).expect("it is there").slots[base + n];
        let mut o = Out::default();
        match what {
            1 => {
                let n = data.count()?;
                o.count(n);
                for _ in 0..n {
                    let (local, letter) = (data.count()?, data.byte()?);
                    if local >= locals {
                        return Err(NO_SLOT);
                    }
                    let v = slot(local);
                    match size(letter) {
                        8 if !matches!(letter, b'J' | b'D') => self.object_told(v, &mut o),
                        _ => {
                            o.byte(letter);
                            Self::bare(letter, v, &mut o);
                        }
                    }
                }
            }
            2 => {
                for _ in 0..data.count()? {
                    let local = data.count()?;
                    if local >= locals {
                        return Err(NO_SLOT);
                    }
                    let v = match self.local_type(&f, local)? {
                        Some(of) => self.said_for(&of, data)?,
                        None => {
                            let letter = data.byte()?;
                            self.given(letter, data)?
                        }
                    };
                    self.sets_local(t, f.frame, local, v)?;
                }
            }
            3 => {
                self.object_told(self.this(t, &f), &mut o);
            }
            _ => return Err(NOT_HERE),
        }
        Ok(o)
    }

    /// The classes that a loader can find: its own, and those of the loaders above it.
    fn seen_by_loader(&mut self, data: &mut In) -> Answer {
        let mut loader = data.long()?;
        let mut loaders = BTreeSet::from([0]);
        while loader != 0 && loaders.insert(loader) {
            self.object_class(loader)?;
            loader = self.named(loader, "parent");
        }
        let of = |c: &u32| {
            let element = self.class(*c).element.as_ref();
            let element = element.map(|e| of_element(e));
            let defined = element.map_or(Some(*c), |e| self.jvm().class_names.get(e).copied());
            defined.is_none_or(|c| loaders.contains(&self.jvm().loader_told(c)))
        };
        let all: Vec<u32> = self.classes().filter(of).collect();
        Ok(out(|o| {
            o.count(all.len());
            all.iter().for_each(|c| o.byte(self.class_kind(*c)).long(*c as i64 + 1).end());
        }))
    }

    fn of_a_module(&mut self, what: u8, data: &mut In) -> Answer {
        let id = data.long()?;
        self.object_class(id)?;
        match what {
            1 => Ok(out(|o| o.text(&self.text(self.named(id, "name")).unwrap_or_default()).end())),
            2 => Ok(out(|o| o.long(self.named(id, "loader")).end())),
            _ => Err(NOT_HERE),
        }
    }
}

fn out(with: impl FnOnce(&mut Out)) -> Out {
    let mut o = Out::default();
    with(&mut o);
    o
}
