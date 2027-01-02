//! A method that the debugger has a thread call where it stands.

use super::values::parameter_types;
use super::wire::{In, Out, Refused, NOT_STOPPED, STUCK, WRONG};
use super::Debugger;
use crate::drive::{Invocation, Invoked, NotInvoked, On};

impl Debugger {
    /// The thread, the method, its arguments and the options, as they stand in each of the commands that call one. `class`
    /// is there if the method's class is said before it.
    pub(super) fn calls(&mut self, on: On, says_class: bool, data: &mut In) -> Result<Out, Refused> {
        let t = self.thread_of(data.long()?)?;
        if !self.stands(t) {
            return Err(NOT_STOPPED);
        }
        if says_class {
            self.class_of(data.long()?)?;
        }
        let method = self.method_of(data.long()?)?;
        let m = &self.jvm().methods[method as usize];
        let (is_static, returns) = (m.flags & 8 != 0, m.name[m.name.find(')').ok_or(WRONG)? + 1..].to_string());
        if is_static != matches!(on, On::Nothing) {
            return Err(WRONG);
        }
        let mut arguments = vec![];
        let types = parameter_types(&m.name);
        if data.count()? != types.len() {
            return Err(WRONG);
        }
        for of in types {
            arguments.push(self.said_for(&of, data)?);
            if matches!(of.as_str(), "J" | "D") {
                arguments.push(0);
            }
        }
        let options = data.int()?;
        let call = Invocation {
            method,
            on,
            arguments,
            is_virtual: options & 2 == 0,
            alone: options & 1 != 0,
            policy: self.policy.clone(),
        };
        let done = self.world.invoke((self.of.0, self.of.1, t), &call);
        if matches!(done, Ok((_, true)) | Err(NotInvoked::Unfinished(_))) && !call.alone {
            // Whoever goes on is told of again.
            let stays = self.world.places_told();
            self.past.retain(|p, _| stays.contains_key(p) || *p == (self.of.0, self.of.1, t));
        }
        let (value, thrown) = match done {
            Ok((Invoked::Returned(v), _)) => (v, 0),
            Ok((Invoked::Threw(e), _)) => (0, e),
            Err(NotInvoked::Wrong) => return Err(WRONG),
            Err(NotInvoked::NotStopped) => return Err(NOT_STOPPED),
            Err(NotInvoked::Unfinished(_)) => return Err(STUCK),
        };
        let mut out = Out::default();
        match on {
            On::New(_) => self.object_told(value, &mut out),
            On::Nothing | On::Object(_) => self.value_told(&returns, value, &mut out),
        }
        self.object_told(thrown, &mut out);
        Ok(out)
    }
}
