//! The code of what any object has, of strings and numbers, and of `Unsafe`.

use crate::jvm::link::{call, types, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::*;
use crate::jvm::{ClassLibrary, Do, Element, Flavour, If, Ins, Jvm, Swapping, Ty, Until};
use crate::memory::hotspot::Stays;
use crate::memory::{Order, Swaps};
use determino_base::strict_math::Function;
use Ins::*;

impl Jvm {
    pub(super) fn objects_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        Some(match (class, method) {
            ("java/lang/Object", "getClass()Ljava/lang/Class;") => vec![Local(0), ClassOf, ReturnValue],
            ("java/lang/Object", "hashCode()I") => self.hash_of_any(),
            ("java/lang/Object", "clone()Ljava/lang/Object;") => {
                let copy = "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V";
                let copy = self.refer(call(STATICALLY, "java/lang/System", copy));
                let mut code = Code::new(&[Local(0), NewLike, SetLocal(1), Local(0), ClassOf, IsArray]);
                code.add(&[If(self::If::Eq, label(0)), Local(0), Const(0), Local(1), Const(0), Local(0), Length, copy]);
                // Field by field, as C2 does it for a small object.
                code.add(&[Goto(label(2))]).mark(0).add(&[Local(0), FieldCount, SetLocal(2)]).mark(1);
                // The header is two fields of Object's on Android.
                let header = Const(if self.flavour == Flavour::Art { 2 } else { 0 });
                code.add(&[Local(2), header, IfTwo(self::If::Eq, label(2)), Local(1), Local(1), Local(2), FieldAt]);
                code.add(&[Local(0), Local(0), Local(2), FieldAt, GetAt(Element::Any, Order::Plain)]);
                code.add(&[PutAt(Element::Any, Order::Plain), Inc(2, -1), Goto(label(1))]);
                code.mark(2);
                if self.collects != crate::jvm::collect::Collects::Never {
                    // A copy has its own finalizer: it is written down where that of any new object is.
                    code.add(&[Local(1), self.refer(call(SPECIAL, "java/lang/Object", "<init>()V"))]);
                }
                code.add(&[Local(1), ReturnValue]).end()
            }
            ("java/lang/Object", "wait0(J)V") => {
                // Local 3: it was notified.
                // In 25 the Java code before it has looked at the time.
                let negative = Some("timeout value is negative".into());
                let negative = Call(self.thrower("java/lang/IllegalArgumentException", negative));
                let mut code = Code::new(&[Local(1), If(self::If::Ge, label(10)), negative]);
                code.mark(10).add(&self.owner("wait", label(11))).mark(11);
                let interrupted = self.get(THREAD, "interrupted", "Z");
                if self.version.threads_own_monitors {
                    code.add(&[CurrentCarrier, interrupted, If(self::If::Ne, label(1))]);
                    self.waits_and_leaves(&mut code, interrupted);
                }
                self.status_by(&mut code, 1, IN_WAIT, IN_TIMED_WAIT, 8);
                code.add(&Self::counts(true));
                code.add(&[CurrentCarrier, interrupted, If(self::If::Ne, label(1))]);
                code.add(&[Local(0), Wait(false), Local(0), Local(1), Until(self::Until::Wait)]);
                code.add(self.waits_by_length()).add(&[Woken(true), SetLocal(3)]);
                code.add(&[
                    Local(3),
                    If(self::If::Ne, label(0)),
                    Local(0),
                    TryAgain(false),
                    If(self::If::Ne, label(3)),
                ]);
                code.add(&self.status(BLOCKED)).add(&[CurrentCarrier]).add(self.counts_after_wait());
                code.add(&[Local(0), Again]).mark(3);
                // Nobody notified it. Once it has the monitor it is called waiting again, until its interrupt is cleared.
                self.status_by(&mut code, 1, IN_WAIT, IN_TIMED_WAIT, 6);
                code.mark(1).add(&[CurrentCarrier, interrupted, If(self::If::Eq, label(2))]);
                let clear = self.put(THREAD, "interrupted", "Z");
                match self.class_library {
                    ClassLibrary::Semeru => {
                        // HotSpot's library does this itself for a virtual thread.
                        code.add(&[CurrentThread, Const(0), clear]);
                    }
                    ClassLibrary::OpenJdk | ClassLibrary::Android => {}
                }
                code.add(&[CurrentCarrier, Const(0), clear, ClearInterrupt]).add(&self.over());
                code.add(&[Call(self.thrower("java/lang/InterruptedException", None))]);
                // Who was notified hasn't been interrupted: or the notice would be lost.
                code.mark(0).add(&[Local(0), Again]).mark(2).add(&self.over()).add(&[Return]).end()
            }
            ("java/lang/Object", "notify()V") => vec![Local(0), Call(self.notify(false)), Return],
            ("java/lang/Object", "notifyAll()V") => vec![Local(0), Call(self.notify(true)), Return],
            ("java/lang/Throwable", "fillInStackTrace(I)Ljava/lang/Throwable;") => {
                // What HotSpot keeps its trace in only has to be something; the JVM finds it by the exception.
                let backtrace = self.put(class, "backtrace", "Ljava/lang/Object;");
                let depth = self.put(class, "depth", "I");
                vec![Local(0), Local(0), backtrace, Local(0), Local(0), Trace, depth, Local(0), ReturnValue]
            }
            (
                "java/lang/StackTraceElement",
                "initStackTraceElements([Ljava/lang/StackTraceElement;Ljava/lang/Object;I)V"
                | "initStackTraceElements([Ljava/lang/StackTraceElement;Ljava/lang/Throwable;)V",
            ) => {
                vec![Local(0), Local(1), TraceElements, Return]
            }
            ("java/lang/NullPointerException", "getExtendedNPEMessage()Ljava/lang/String;") => {
                vec![Local(0), WhatWasNull, ReturnValue]
            }
            ("jdk/internal/misc/Unsafe", "throwException(Ljava/lang/Throwable;)V") => vec![Local(1), Throw],
            ("jdk/internal/misc/Unsafe", "getLoadAverage0([DI)I") => vec![Const(-1), ReturnValue],
            // The bits are what is there.
            ("java/lang/Float", "floatToRawIntBits(F)I" | "intBitsToFloat(I)F") => vec![Local(0), ReturnValue],
            ("java/lang/Double", "doubleToRawLongBits(D)J" | "longBitsToDouble(J)D") => vec![LocalWide(0), ReturnWide],
            ("java/lang/StringUTF16", "isBigEndian()Z") => {
                vec![Const(self.byte_order().is_big() as i64), ReturnValue]
            }
            // A constant of the JDK that is there, which may be one for another processor.
            ("jdk/internal/util/Architecture", "isLittleEndian()Z") => {
                vec![Const(!self.byte_order().is_big() as i64), ReturnValue]
            }
            ("java/lang/String", "intern()Ljava/lang/String;") => {
                let (value, coder) = (self.get(class, "value", "[B"), self.get(class, "coder", "B"));
                vec![Local(0), Local(0), value, Local(0), coder, Intern, ReturnValue]
            }
            // Of 17; those after it have Java code for all of them.
            ("java/lang/StrictMath", name) if self.version.computes_strictly_outside_java => {
                let f = Function::named(name)?;
                let first: &[Ins] = &[LocalWide(0), LocalWide(2)];
                [&first[..f.takes()], &[Exact(f), ReturnWide]].concat()
            }
            ("java/util/concurrent/atomic/AtomicLong", "VMSupportsCS8()Z") => vec![Const(1), ReturnValue],
            ("jdk/internal/misc/Unsafe", m) => return self.unsafe_method(m),
            _ => return None,
        })
    }

    pub(super) fn array_copy(&mut self) -> Vec<Ins> {
        // From the end if the array is moved up within itself: the checks say so.
        let mut code = Code::new(&[Local(0), Local(1), Local(2), Local(3), Local(4), CopyChecks]);
        code.add(&[If(self::If::Ne, label(3))]);
        for (by, first, [begins, body, next]) in [(1, Const(-1), [0, 1, 2]), (-1, Local(4), [3, 4, 5])] {
            code.mark(begins).add(&[first, SetLocal(5), CopiesByVector, If(self::If::Eq, label(next)), CopyVector(by)]);
            code.add(&[Goto(label(next))]).mark(body).add(&[GetElement(Element::Any), PutElement(Element::Any)]);
            code.mark(next).add(&[CopyNext(by, label(body)), Return]);
        }
        code.end()
    }

    /// Many of these have a
    /// body in the JDK, in terms of a stronger one or of bytes in a word; HotSpot has its own code for them, as here.
    fn unsafe_method(&mut self, m: &str) -> Option<Vec<Ins>> {
        const FIELD: &str = "java/lang/reflect/Field";
        let (name, _) = m.split_once('(')?;
        if let Some(code) = self.memory_method(m) {
            return Some(code);
        }
        match name {
            "objectFieldOffset1" => {
                let hears = self.hearing();
                return Some(vec![Local(1), Local(2), hears, FieldOffset, ReturnWide]);
            }
            "objectFieldOffset0" | "staticFieldOffset0" => {
                return Some(vec![Local(1), self.get(FIELD, "slot", "I"), Const(0), ReturnWide]);
            }
            "staticFieldBase0" => {
                return Some(vec![Local(1), self.get(FIELD, "clazz", "Ljava/lang/Class;"), StaticBase, ReturnValue]);
            }
            "arrayBaseOffset0" | "arrayIndexScale0" => {
                let mut code = Code::new(&[]);
                if self.version.refuses_arrays_of_arrays {
                    let text = "Arrays of a concrete value class don't have a single base and offset".to_string();
                    let refused = Call(self.thrower("java/lang/IllegalArgumentException", Some(text)));
                    code.add(&[Local(1), ComponentType, Dup(1, 0), SetLocal(2), If(self::If::Eq, label(0))]);
                    code.add(&[Local(2), IsArray, If(self::If::Eq, label(0)), refused]).mark(0);
                }
                return Some(code.add(&[Local(1), Scale { first: name == "arrayBaseOffset0" }, ReturnValue]).end());
            }
            // No field holds a value itself without previews, but always a reference to one.
            "fieldLayout0" | "arrayLayout0" | "isFlatField0" | "hasNullMarker0" => {
                return Some(vec![Const(0), ReturnValue]);
            }
            // An array of value classes would have its own, but there are none.
            "arrayInstanceBaseOffset0" => return Some(vec![Local(1), ClassOf, Scale { first: true }, ReturnValue]),
            "arrayInstanceIndexScale0" => return Some(vec![Local(1), ClassOf, Scale { first: false }, ReturnValue]),
            "getFieldMap0" => return Some(vec![Local(1), AboutClass(About::FieldMap), ReturnValue]),
            "shouldBeInitialized0" => return Some(vec![Local(1), NeedsInit, ReturnValue]),
            "allocateInstance" => return Some(vec![Local(1), InitClass, Local(1), NewOfClass, ReturnValue]),
            // This, and then as a loader's own.
            "defineClass0" => return Some(self.defines([5, 1, 2, 3, 4, 6])),
            "ensureClassInitialized0" => return Some(vec![Local(1), InitClass, Return]),
            "fullFence" => return Some(vec![Fence, Return]),
            "storeFence" => return Some(vec![StoreFence(Stays::All), Return]),
            "storeStoreFence" => return Some(vec![StoreFence(Stays::Stores), Return]),
            "loadFence" | "loadLoadFence" => return Some(vec![LoadFence, Return]),
            "unpark" => return Some(vec![Local(1), Unpark, Return]),
            "park" => {
                let flag = self.get(THREAD, "interrupted", "Z");
                let mut code = Code::new(&[]);
                self.status_by(&mut code, 2, PARKED, PARKED_TIMED, 8);
                code.add(&Self::counts(true));
                code.add(&[CurrentCarrier, flag, Local(1), Local(2), Until(self::Until::Park)]);
                code.add(self.waits_by_length()).add(&[Park]);
                return Some(code.add(&self.over()).add(&[Return]).end());
            }
            _ => {}
        }
        let access = self.as_interpreted(access(m)?);
        let (arguments, back) = types(&m[name.len()..]);
        let last = arguments.last()?;
        let wide = |t: &str| matches!(t, "J" | "D");
        // One that isn't at a multiple of its size, which the processors do in parts if they have to: the JDK has code
        // that goes by the parts that are. Not for those with an order, which no processor promises to do so.
        let parts = |d: &str| match d {
            "S" => Some(("Short", "S", 1)),
            "C" => Some(("Char", "C", 1)),
            "I" | "F" => Some(("Int", "I", 3)),
            "J" | "D" => Some(("Long", "J", 7)),
            _ => None,
        };
        let unless_across = |j: &mut Jvm, code: &mut Code, d: &str, at_once: Vec<Ins>, put: bool, order: Order| {
            if let Some((kind, d, over)) = parts(d).filter(|_| order == Order::Plain) {
                code.add(&[Local(2), Const(over), Do(Ty::Int, self::Do::And)]);
                code.add(&[If(self::If::Ne, label(0))]).add(&at_once).mark(0).add(&[Local(0), Local(1)]);
                code.add(&[Local(2), Local(3)]);
                if put {
                    code.add(&[Local(4)]).add(if d == "J" { &[Local(5)] } else { &[] });
                    let of = format!("put{kind}Unaligned(Ljava/lang/Object;J{d})V");
                    code.add(&[j.refer(call(VIRTUAL, "jdk/internal/misc/Unsafe", &of)), Return]);
                } else {
                    let of = format!("get{kind}Unaligned(Ljava/lang/Object;J){d}");
                    let back = if d == "J" { ReturnWide } else { ReturnValue };
                    code.add(&[j.refer(call(VIRTUAL, "jdk/internal/misc/Unsafe", &of)), back]);
                }
            } else {
                code.add(&at_once);
            }
        };
        match access {
            Access::Get(e, order, _) => {
                let mut at_once = vec![Local(1), Local(2), GetAt(e, order)];
                at_once.extend(if wide(back) { vec![Const(0), ReturnWide] } else { vec![ReturnValue] });
                let mut code = Code::new(&[]);
                unless_across(self, &mut code, back, at_once, false, order);
                Some(code.end())
            }
            Access::Put(e, order, _) => {
                let at_once = vec![Local(1), Local(2), Local(4), PutAt(e, order), Return];
                let mut code = Code::new(&[]);
                unless_across(self, &mut code, last, at_once, true, order);
                Some(code.end())
            }
            Access::Swap(e, how) => {
                let new = if wide(last) { 6 } else { 5 };
                let mut code = vec![Local(1), Local(2), Local(4), Local(new), SwapAt(e, how)];
                code.extend(if wide(back) { vec![Const(0), ReturnWide] } else { vec![ReturnValue] });
                Some(code)
            }
        }
    }
}

impl Jvm {
    /// Where the JDK's code is interpreted too, an opaque access is a volatile one: the JDK's Java code for it calls that,
    /// and only a compiler has another for it.
    fn as_interpreted(&self, access: Access) -> Access {
        let is_volatile = self.is_all_interpreted;
        match access {
            Access::Get(e, _, true) if is_volatile => Access::Get(e, Order::Volatile, true),
            Access::Put(e, _, true) if is_volatile => Access::Put(e, Order::Volatile, true),
            other => other,
        }
    }
}

/// What a method of `Unsafe`'s does with one place, which it is given as an object and an offset.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum Access {
    /// And whether it is opaque, which counts as plain for the processor but not for a compiler.
    Get(Element, Order, bool),
    Put(Element, Order, bool),
    Swap(Element, Swapping),
}

/// By the method's name and descriptor.
pub(crate) fn access(m: &str) -> Option<Access> {
    let (name, descriptor) = m.split_once('(')?;
    if !descriptor.starts_with("Ljava/lang/Object;J") {
        return None;
    }
    let (arguments, back) = types(&m[name.len()..]);
    let last = arguments.last()?;
    let of_mode = |rest: &str| {
        let kinds = ["Int", "Long", "Reference", "Byte", "Short", "Char", "Boolean", "Float", "Double"];
        let mode = kinds.iter().find_map(|k| rest.strip_prefix(k))?;
        Some(match mode {
            "Volatile" => (Order::Volatile, false),
            "Acquire" | "Release" => (Order::AcquireRelease, false),
            "" | "Opaque" => (Order::Plain, mode == "Opaque"),
            _ => return None,
        })
    };
    let element = |t: &str, opaque: bool| match Element::of(t) {
        Element::Wide if opaque => Element::Whole,
        e => e,
    };
    if let Some((order, opaque)) = name.strip_prefix("get").and_then(of_mode).filter(|_| arguments.len() == 2) {
        return Some(Access::Get(element(back, opaque), order, opaque));
    }
    if let Some((order, opaque)) = name.strip_prefix("put").and_then(of_mode).filter(|_| arguments.len() == 3) {
        return Some(Access::Put(element(last, opaque), order, opaque));
    }
    let swaps = ["compareAndSet", "compareAndExchange", "weakCompareAndSet"].iter().any(|p| name.starts_with(p));
    if !swaps || arguments.len() != 4 {
        return None;
    }
    let order = match () {
        () if name.ends_with("Acquire") => Swaps::Acquire,
        () if name.ends_with("Release") => Swaps::Release,
        () if name.ends_with("Plain") => Swaps::Plain,
        () => Swaps::Volatile,
    };
    let tells = back != "Z" || name.contains("Exchange");
    Some(Access::Swap(Element::of(last), Swapping { tells, order, weak: name.starts_with("weak") }))
}
