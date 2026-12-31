//! What a `MethodHandle` calls. If the compiler knows the handle, as one in a `static final` field, it knows the code that
//! the JDK has made for its form, and what that calls in the end; all of it can be taken in where the call is. What the
//! handle gets to are fields that never change, so they are known, too. A handle that comes from anywhere else is called.

use crate::compiler::access::field;
use crate::compiler::graph::{Graph, Place, Slice, N};
use crate::jvm::link::Found;
use crate::jvm::link::ABSTRACT;
use crate::jvm::{holds, Do, Element, Ins, Jvm, Ty};

const IS_CONSTANT: &str = "java/lang/invoke/MethodHandleImpl.isCompileConstant(Ljava/lang/Object;)Z";
const PROFILE: &str = "java/lang/invoke/MethodHandleImpl.profileBoolean(Z[I)Z";
const HANDLE: &str = "java/lang/invoke/MethodHandle";

/// Classes whose final fields both compilers take for constants, once the object is one: the JDK's own that nobody changes
/// by reflection.
const TRUSTED: [&str; 3] = ["java/lang/invoke/", "java/lang/reflect/", "jdk/internal/reflect/"];

/// HotSpot's trusts these as well. Of the packages themselves, not of those below.
const TRUSTED_BY_C2: [&str; 4] =
    ["java/lang/", "jdk/internal/foreign/", "jdk/internal/foreign/layout/", "jdk/internal/vm/vector/"];

impl Graph<'_> {
    /// The value of a final field of an object that the compiler knows.
    pub(super) fn constant_field(&self, jvm: &Jvm, s: Slice, e: Element, object: i64) -> Option<i64> {
        let Place::Field(k, at) = s.place else { return None };
        let class = &jvm.classes[k as usize];
        let is_in = |p: &&str| class.name.rfind('/').is_some_and(|n| class.name[..=n] == **p);
        let is_trusted = TRUSTED.iter().any(is_in)
            || !self.by_statements
                && (class.is_hidden() || &*class.name != "java/lang/System" && TRUSTED_BY_C2.iter().any(is_in));
        (s.fixed && is_trusted).then(|| e.cut(self.memory.at(object as u64 + at as u64, e.size())))
    }

    /// Of a call by a site that has been linked: the form's code, whose arguments then have what the site is linked to. The
    /// handle, or what the site is linked to, is a constant.
    pub(super) fn form_for(&mut self, jvm: &Jvm, ins: Ins, of: &mut Vec<N>) -> Option<u32> {
        let (Ins::Linked(m, with) | Ins::LinkedOn(m, with)) = ins else { return None };
        let is_form = |m: u32| jvm.member_of(&jvm.methods[m as usize]).is_some_and(|f| f.of_form);
        let is_handle =
            |o: i64| jvm.object(o).is_ok_and(|o| jvm.class_names.get(HANDLE).is_some_and(|h| jvm.is_a(o.class, *h)));
        let on = match ins {
            Ins::LinkedOn(..) => self.number(*of.first()?)?,
            _ => with as i64,
        };
        if !is_form(m) || !is_handle(on) {
            return None;
        }
        if with != 0 {
            of.push(self.constant(with as i64));
        }
        Some(m)
    }

    /// Whether a method is always taken in: of the code between a handle and what it calls, all that is the JDK's.
    pub(super) fn is_sure(&self, jvm: &Jvm, part: usize, m: u32) -> bool {
        let is_forced = |m: u32| jvm.member_of(&jvm.methods[m as usize]).is_some_and(|f| f.of_form || f.forced);
        let is_jdks = |m: u32| jvm.is_jdks(jvm.methods[m as usize].class);
        let is_small = jvm.methods[m as usize].code.len() < 5;
        self.parts[part].is_between && is_jdks(m) && (is_forced(m) || is_small)
    }

    /// In place of a call of the JVM's own that goes on to another method: the call of that, and what it is given. And in
    /// place of one that depends on the object, if the compiler knows that.
    pub(super) fn behind(&self, jvm: &Jvm, ins: Ins, of: &[N]) -> Option<(Ins, u32, Vec<N>)> {
        if let Ins::CallVirtual(selector, _) = ins {
            let m = jvm.virtual_method(self.number(*of.first()?).filter(|o| *o != 0)?, selector).ok()?;
            let is_there = jvm.methods[m as usize].flags & ABSTRACT == 0;
            return is_there.then(|| (Ins::CallDirect(m), m, of.to_vec()));
        }
        let (Ins::Call(m) | Ins::CallDirect(m)) = ins else { return None };
        let name = jvm.methods[m as usize].name.strip_prefix("the JVM's ")?;
        let short = name.split('(').next()?;
        let get = |object: i64, name: &str| field(jvm, self.memory, object, name).filter(|v| *v != 0);
        let target = |member: i64| Some(get(get(member, "method")?, "vmtarget")? as u32);
        let mut of = of.to_vec();
        if short == "invokeBasic" {
            let form = get(self.number(*of.first()?)?, "form")?;
            let m = target(get(form, "vmentry")?)?;
            return Some((Ins::Call(m), m, of));
        }
        if !short.starts_with("linkTo") {
            return None;
        }
        let member = self.number(of.pop()?).filter(|m| *m != 0)?;
        let m = target(member)?;
        let ins = match short {
            "linkToStatic" => Ins::Call(m),
            "linkToSpecial" => Ins::CallDirect(m),
            "linkToVirtual" => Ins::CallVirtual(field(jvm, self.memory, member, "vmindex")? as u32, m),
            // An object of another class throws there, which a call by the interface wouldn't say in the same words.
            _ => return None,
        };
        Some((ins, m, of))
    }

    /// What the compiler has in place of a call of a method that is there for it.
    pub(super) fn instead_of(&mut self, jvm: &Jvm, m: u32, of: &[N]) -> Option<N> {
        match &*jvm.methods[m as usize].name {
            IS_CONSTANT => Some(self.constant(self.number(of[0]).is_some() as i64)),
            // It counts how a test ends, for C2, and gives what it was given.
            PROFILE if self.by_statements || self.number(of[1]).is_some() => Some(of[0]),
            _ => None,
        }
    }

    /// The result of what is calculated from constants.
    pub(super) fn is_known_as(&self, ins: Ins, of: &[N]) -> Option<i64> {
        let all: Option<Vec<i64>> = of.iter().map(|n| self.number(*n)).collect();
        match (ins, &all?[..]) {
            (Ins::Convert(Ty::Int, Ty::Long), [a]) => Some(*a),
            (Ins::Do(Ty::Int, Do::And), [a, b]) => Some(a & b),
            _ => None,
        }
    }

    /// Where a branch goes if the compiler knows what it asks for.
    pub(super) fn is_known_way(&self, ins: Ins, of: &[N]) -> Option<bool> {
        let all: Option<Vec<i64>> = of.iter().map(|n| self.number(*n)).collect();
        match (ins, &all?[..]) {
            (Ins::If(how, _), [a]) => Some(holds(how, *a, 0)),
            (Ins::IfTwo(how, _), [a, b]) => Some(holds(how, *a, *b)),
            _ => None,
        }
    }
}

/// The JDK has these for compilers, which put something else in their place.
pub(super) fn is_for_compilers(name: &str) -> bool {
    matches!(name, IS_CONSTANT | PROFILE)
}

/// A method's instructions, those among them that no thread has come to found already, as far as their classes are there:
/// a compiler finds them by their names.
pub(super) fn ahead(jvm: &mut Jvm, m: u32) -> Vec<Ins> {
    let mut code = jvm.methods[m as usize].code.clone();
    for i in &mut code {
        if let Ins::Find(r) = *i {
            if let Ok(Found::Keep(found)) = jvm.find(r, 0, m) {
                *i = found;
            }
        }
    }
    code
}
