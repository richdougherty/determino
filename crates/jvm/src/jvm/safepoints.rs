//! Where a real JVM could collect an object that a method holds only in a local that nothing reads again.
//!
//! Two things have to come together. The method has to have let go of the object, and the thread has to be at a place
//! where the JVM can stop it: a safepoint.
//!
//! HotSpot's interpreter keeps what is in a local until the method ends or the local is written: its maps of a frame
//! (`OopMapCache`) go by types only. Compiled code keeps what may still be read, by the bytecode (`ciMethod::liveness_at_bci`),
//! and it has safepoints at calls that aren't compiled in place, at the back edges of loops, at returns, and in the calls
//! of the runtime: for an allocation, a monitor, a class that isn't linked yet. An uncommon trap goes on in the interpreter
//! with the live locals only, so a branch that C2 has left out is a place too.
//!
//! OpenJ9's interpreter goes by what is still read as well (`j9localmap_LocalBitsForPC`), and so does its compiled code.
//! It asks for a stop when a method with bytecode begins and at back edges.

use crate::jvm::compiled::next;
use crate::jvm::{Flavour, Init, Ins, Jvm, Method, Ref, Thread};

/// HotSpot compiles no method with more bytes of code than this (`HugeMethodLimit`).
const HUGE: usize = 8000;

/// What stops a thread for a collection.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Safepoint {
    Call,
    Entry,
    BackEdge,
    Return,
    /// The interpreter asks at each branch.
    Branch,
    Allocation,
    Monitor,
    Linking,
    /// Compiled code goes on in the interpreter: only C2's, and only if this way was never taken when it was compiled.
    Trap,
}

impl Safepoint {
    pub fn name(self) -> &'static str {
        match self {
            Safepoint::Call => "call",
            Safepoint::Entry => "method entry",
            Safepoint::BackEdge => "loop back edge",
            Safepoint::Return => "return",
            Safepoint::Branch => "branch",
            Safepoint::Allocation => "allocation",
            Safepoint::Monitor => "monitor enter",
            Safepoint::Linking => "class linking",
            Safepoint::Trap => "uncommon trap",
        }
    }
}

impl Jvm {
    /// Whether HotSpot has this method's code always within that of its caller, or has instructions for it that don't stop:
    /// for the accesses of `Unsafe`, its copy, and what is calculated from bytes. Other intrinsics can call the runtime.
    fn is_in_place(&self, m: &Method) -> bool {
        let Some(member) = self.member_of(m) else { return false };
        let is_plain = m.name.starts_with("jdk/internal/misc/Unsafe.") || m.name.starts_with("java/util/zip/");
        // It marks these as well, and calls them.
        let calls = matches!(&*member.name, "park" | "unpark" | "allocateInstance");
        member.forced || member.in_place && is_plain && !calls
    }

    fn is_ready(&self, class: &str) -> bool {
        self.class_names.get(class).is_some_and(|c| matches!(self.classes[*c as usize].init, Init::Done))
    }

    /// The method that a call is of, if the instruction says it.
    fn called(&self, ins: Ins) -> Option<&Method> {
        match ins {
            Ins::Call(id)
            | Ins::CallDirect(id)
            | Ins::CallDirectIn(id, _)
            | Ins::CallVirtual(_, id)
            | Ins::CallInterface(_, id, _)
            | Ins::Linked(id, _)
            | Ins::LinkedOn(id, _) => self.methods.get(id as usize),
            Ins::Find(r) => match &self.refs[r as usize] {
                Ref::Method { class, name, .. } => {
                    let id = self.method_names.get(&*format!("{class}.{name}"));
                    id.and_then(|id| self.methods.get(*id as usize))
                }
                _ => None,
            },
            _ => None,
        }
    }

    /// Whether [`Jvm::safepoint`] can say anything here: quick, for whoever asks before each step.
    pub fn may_be_a_safepoint(&self, method: u32, at: u32) -> bool {
        at == 0
            || self.methods[method as usize].code.get(at as usize).is_some_and(|ins| {
                matches!(
                    ins,
                    Ins::Find(_)
                        | Ins::InitThat(_)
                        | Ins::New(_)
                        | Ins::NewArray(_)
                        | Ins::NewLike
                        | Ins::Lambda(..)
                        | Ins::Enter
                        | Ins::Return
                        | Ins::ReturnValue
                        | Ins::ReturnWide
                        | Ins::ReturnCut(_)
                        | Ins::Call(_)
                        | Ins::CallDirect(_)
                        | Ins::CallDirectIn(..)
                        | Ins::CallVirtual(..)
                        | Ins::CallInterface(..)
                        | Ins::Linked(..)
                        | Ins::LinkedOn(..)
                        | Ins::Throw
                        | Ins::If(..)
                        | Ins::IfTwo(..)
                        | Ins::Goto(_)
                        | Ins::Switch(_)
                )
            })
    }

    /// Where the thread stands, what could stop it for a collection while the method of this frame (0: the outermost) has let
    /// go of a local. For HotSpot this method is compiled then: its interpreter lets go of nothing. None: no real JVM of
    /// this flavour could collect here.
    pub fn safepoint(&self, thread: &Thread, frame: usize) -> Option<Safepoint> {
        let is_hotspot = match self.flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        let method = |i: usize| &self.methods[thread.frames[i].method as usize];
        if is_hotspot && self.code_size(method(frame)) > HUGE {
            return None;
        }
        // The innermost with bytecode: above it are native methods, and what the JVM has in the place of others.
        let has_bytecode = |i: usize| !method(i).bytecode.is_empty() && method(i).own.is_none();
        let top = (frame..thread.frames.len()).rev().find(|i| has_bytecode(*i))?;
        if top + 1 < thread.frames.len() {
            return (!self.is_in_place(method(top + 1))).then_some(Safepoint::Call);
        }
        let (m, at) = (method(top), thread.frames[top].at);
        // Compiled as a part of the frame's method, for certain.
        let is_within = top > frame && is_hotspot && (frame + 1..=top).all(|i| self.is_in_place(method(i)));
        let may_be_apart = top > frame && !is_within;
        // What a method was called with is there while it begins (OpenJ9's `getLocalsMap`), but not what its callers let go of.
        if at == 0 && top > frame && !is_within {
            return Some(Safepoint::Entry);
        }
        let ins = *m.code.get(at as usize)?;
        // OpenJ9 asks once the method has begun.
        let is_call =
            || (is_hotspot && !self.called(ins).is_some_and(|m| self.is_in_place(m))).then_some(Safepoint::Call);
        match ins {
            // The compilers know what no thread has come by, if its class is there.
            Ins::Find(r) => match &self.refs[r as usize] {
                Ref::Method { class, .. } | Ref::Field { class, .. } | Ref::New(class) if !self.is_ready(class) => {
                    Some(Safepoint::Linking)
                }
                Ref::Method { .. } => is_call(),
                Ref::New(_) | Ref::NewArray(_) => Some(Safepoint::Allocation),
                Ref::Field { .. } => None,
                Ref::Cast(class) | Ref::InstanceOf(class) | Ref::Mirror(class) => {
                    (!self.class_names.contains_key(&**class)).then_some(Safepoint::Linking)
                }
                _ => Some(Safepoint::Linking),
            },
            Ins::InitThat(c) => (!matches!(self.classes[c as usize].init, Init::Done)).then_some(Safepoint::Linking),
            Ins::New(_) | Ins::NewArray(_) | Ins::NewLike | Ins::Lambda(..) => Some(Safepoint::Allocation),
            Ins::Enter => Some(Safepoint::Monitor),
            Ins::Return | Ins::ReturnValue | Ins::ReturnWide | Ins::ReturnCut(_) => {
                (is_hotspot && !is_within).then_some(Safepoint::Return)
            }
            Ins::Call(_)
            | Ins::CallDirect(_)
            | Ins::CallDirectIn(..)
            | Ins::CallVirtual(..)
            | Ins::CallInterface(..)
            | Ins::Linked(..)
            | Ins::LinkedOn(..) => is_call(),
            Ins::Throw => Some(Safepoint::Call),
            Ins::If(..) | Ins::IfTwo(..) | Ins::Goto(_) | Ins::Switch(_) => {
                if next(self, ins, at).iter().any(|to| *to <= at) {
                    return Some(Safepoint::BackEdge);
                }
                match (is_hotspot, may_be_apart, ins) {
                    (false, ..) => None,
                    (_, true, _) => Some(Safepoint::Branch),
                    (_, _, Ins::Goto(_)) => None,
                    _ => Some(Safepoint::Trap),
                }
            }
            _ => None,
        }
    }
}
