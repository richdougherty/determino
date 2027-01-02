//! What a debugger turns another way, and what it is told of methods and monitors.

use super::values::Standing;
use super::wire::{In, Out, Refused, MISMATCH, NOT_HERE, NOT_STOPPED, NO_MORE_FRAMES, OPAQUE_FRAME, STUCK};
use super::{Debugger, CONTENDED, CONTENDS, LEAVES_WITH, WAITED, WAITS};
use crate::drive::{NotChanged, NotTurned, Who};
use crate::guest::Stop;
use crate::jvm::flavour::Flavour;
use crate::jvm::Ins;

const NATIVE: u16 = 0x100;

/// What a thread has come to with a monitor.
pub(super) struct Met {
    pub(super) kind: u8,
    monitor: i64,
    at: Standing,
    /// The class that a wish is asked about: of the monitor for a wait, else of the method.
    pub(super) class: u32,
    /// The object that the method is called on.
    pub(super) this: i64,
    /// How long it is about to wait, or whether its time was over.
    more: i64,
}

impl From<NotTurned> for Refused {
    fn from(why: NotTurned) -> Refused {
        match why {
            NotTurned::NotInJava | NotTurned::CalledByTheJvm => OPAQUE_FRAME,
            NotTurned::NoCaller => NO_MORE_FRAMES,
            NotTurned::Stuck => STUCK,
        }
    }
}

impl Debugger {
    /// The method of `Object` that waits, by what its library calls it.
    pub(super) fn waiting_method(&self) -> Option<String> {
        let all = ["java/lang/Object.wait0(J)V", "java/lang/Object.waitImpl(JI)V", "java/lang/Object.wait(J)V"];
        let jvm = self.jvm();
        let is_native =
            |n: &&&str| jvm.method_names.get(**n).is_some_and(|m| jvm.methods[*m as usize].flags & NATIVE != 0);
        all.iter().find(is_native).map(|n| n.to_string())
    }

    /// What the thread has come to, if it is something with a monitor that it wasn't at before.
    pub(super) fn meets(&mut self, who: Who) -> Result<Option<Met>, Stop> {
        let t = who.2;
        let asked = |kinds: &[u8]| self.wishes.iter().any(|w| kinds.contains(&w.kind) && w.left != Some(0));
        let (locks, waits) = (asked(&[CONTENDS, CONTENDED]), asked(&[WAITS, WAITED]));
        if !locks && !waits {
            return Ok(None);
        }
        let Some(thread) = self.thread(t) else { return Ok(None) };
        let (jvm, ahead) = (self.jvm(), thread.monitor_ahead(self.jvm()));
        let Some(f) = thread.frames.last() else { return Ok(None) };
        let m = &jvm.methods[f.method as usize];
        let first = self.frames(t).into_iter().next();
        let met = |kind, monitor, at: Standing, class, more| {
            let this = self.this(t, &at);
            Ok(Some(Met { kind, monitor, class, this, more, at }))
        };
        let of_method = |at: &Standing| jvm.methods[at.method as usize].class;
        if let Some((monitor, at)) = self.contended.get(&t).cloned() {
            if ahead == monitor {
                return Ok(None);
            }
            let class = of_method(&at);
            self.contended.remove(&t);
            return Ok(Some(Met { kind: CONTENDED, monitor, class, this: 0, more: 0, at }));
        }
        let waiting = self.waiting_method();
        let is_wait = |f: &&crate::jvm::thread::Frame| {
            waiting.as_ref().is_some_and(|n| *jvm.methods[f.method as usize].name == **n)
        };
        let wait = thread.frames.iter().rev().take(2).find(is_wait);
        if let Some(wait) = wait.filter(|_| waits && thread.first.is_none()) {
            let Some(at) = first else { return Ok(None) };
            let monitor = thread.slots[wait.base as usize];
            let class = self.object_class(monitor).unwrap_or(0);
            if f.method == wait.method && f.at == 0 {
                let met = met(WAITS, monitor, at, class, thread.slots[f.base as usize + 1]);
                self.waits.insert(t);
                return met;
            }
            // It has just been woken, and hasn't got the monitor again.
            let has_woken = f.at > 0 && matches!(m.code.get(f.at as usize - 1), Some(Ins::Woken(_)));
            if has_woken && self.waits.contains(&t) {
                let was_notified = thread.slots.last() != Some(&0);
                let over = !was_notified && !self.process().monitors.interrupted.contains(&t);
                let met = met(WAITED, monitor, at, class, over as i64);
                self.waits.remove(&t);
                return met;
            }
            return Ok(None);
        }
        let in_wait = thread.frames.iter().any(|f| is_wait(&f));
        let blocks = locks && !in_wait && ahead != 0 && !self.world.can_go(who)?;
        let class = first.as_ref().map_or(0, of_method);
        if !in_wait {
            self.waits.remove(&t);
        }
        if !blocks {
            return Ok(None);
        }
        let Some(at) = first else { return Ok(None) };
        let this = self.this(t, &at);
        self.contended.insert(t, (ahead, at.clone()));
        Ok(Some(Met { kind: CONTENDS, monitor: ahead, at, class, this, more: 0 }))
    }

    pub(super) fn met_told(&self, t: u32, met: &Met) -> Out {
        let mut out = Out::default();
        out.long(self.thread_number(t));
        self.object_told(met.monitor, &mut out);
        self.place_told(&met.at, &mut out);
        match met.kind {
            WAITS => out.long(met.more).end(),
            WAITED => out.truth(met.more != 0).end(),
            _ => {}
        }
        out
    }

    /// Of a call that begins or returns; none if it is one of the JVM's own, that no debugger sees.
    pub(super) fn call_told(&self, kind: u8, t: u32) -> Option<Out> {
        let f = self.frames(t).into_iter().next()?;
        let thread = self.thread(t)?;
        if f.frame + 1 != thread.frames.len() || self.returning(t).is_some() {
            return None;
        }
        let mut out = Out::default();
        out.long(self.thread_number(t));
        self.place_told(&f, &mut out);
        if kind == LEAVES_WITH {
            let name = &self.jvm().methods[f.method as usize].name;
            let returns = name.rsplit(')').next()?;
            let wide = matches!(returns, "J" | "D") as usize;
            let value = if returns == "V" { 0 } else { thread.slots[thread.slots.len() - 1 - wide] };
            self.value_told(returns, value, &mut out);
        }
        Some(out)
    }

    /// Where a thread stood when the debugger had it return early, which it does once it goes on.
    pub(super) fn returning(&self, t: u32) -> Option<&Standing> {
        let innermost = self.thread(t)?.frames.last()?;
        self.returning.get(&t).filter(|r| r.0 == innermost.method).map(|r| &r.1)
    }

    /// The thread's calls from this one in have never been.
    pub(super) fn takes_back_calls(&mut self, data: &mut In) -> Result<Out, Refused> {
        let t = self.thread_of(data.long()?)?;
        if !self.stands(t) {
            return Err(NOT_STOPPED);
        }
        let until = self.frame(t, data.long()?)?.frame;
        let before = self.world.clone();
        while self.frames(t).first().is_some_and(|f| f.frame >= until) {
            if let Err(why) = self.world.takes_back_a_call((self.of.0, self.of.1, t)) {
                self.world = before;
                // For OpenJ9 a method without bytecode has called the last.
                let is_openj9 = match self.jvm().flavour {
                    Flavour::OpenJ9 => true,
                    Flavour::HotSpot | Flavour::Art => false,
                };
                return Err(if is_openj9 && why == NotTurned::NoCaller { OPAQUE_FRAME } else { why.into() });
            }
        }
        // It comes to where it stands anew.
        self.past.remove(&(self.of.0, self.of.1, t));
        Ok(Out::default())
    }

    pub(super) fn returns_early(&mut self, t: u32, data: &mut In) -> Result<(), Refused> {
        if !self.stands(t) {
            return Err(NOT_STOPPED);
        }
        let letter = data.byte()?;
        let value = if letter == b'V' { 0 } else { self.given(letter, data)? };
        let f = self.frames(t).into_iter().next().ok_or(NO_MORE_FRAMES)?;
        if self.returning(t).is_some() {
            return Err(NOT_STOPPED);
        }
        let returns = self.jvm().methods[f.method as usize].name.rsplit(')').next().unwrap_or("V").to_string();
        let is_object = |l: u8| matches!(l, b'L' | b'[' | b's' | b't' | b'g' | b'l' | b'c');
        let first = returns.as_bytes()[0];
        if first != letter && !(is_object(first) && is_object(letter)) {
            return Err(MISMATCH);
        }
        if is_object(first) && value != 0 && !self.is_of(value, &returns)? {
            return Err(MISMATCH);
        }
        let slots: &[i64] = match first {
            b'V' => &[],
            b'J' | b'D' => &[value, 0],
            _ => &[value],
        };
        let made = self.world.returns_early((self.of.0, self.of.1, t), slots)?;
        self.returning.insert(t, (made, f));
        Ok(())
    }

    pub(super) fn changes_classes(&mut self, data: &mut In) -> Result<(), Refused> {
        let mut all = vec![];
        for _ in 0..data.count()? {
            let class = self.class_of(data.long()?)?;
            let bytes = (0..data.count()?).map(|_| data.byte()).collect::<Result<Vec<_>, _>>()?;
            all.push((class, bytes));
        }
        self.world.changes_classes(self.of, all).map_err(|why| match why {
            NotChanged::Never => NOT_HERE,
            NotChanged::Stuck => STUCK,
            NotChanged::Wrong(what) => match what {
                "java/lang/NoClassDefFoundError" => Refused(69),
                "java/lang/ClassCircularityError" => Refused(61),
                "java/lang/UnsupportedClassVersionError" => Refused(68),
                "java/lang/VerifyError" => Refused(62),
                _ => Refused(60),
            },
            NotChanged::Other(what) => match what {
                "add a method" => Refused(63),
                "delete a method" => Refused(67),
                "change superclass or interfaces" => Refused(66),
                "change the class modifiers" => Refused(70),
                "change method modifiers" => Refused(71),
                "change the schema (add/remove fields)" => Refused(64),
                _ => Refused(72),
            },
        })
    }
}
