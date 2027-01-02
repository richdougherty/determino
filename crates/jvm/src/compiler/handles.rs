//! What a `MethodHandle` calls. If the compiler knows the handle, as one in a `static final` field, it knows the code that
//! the JDK has made for its form, and what that calls in the end; all of it can be taken in where the call is. What the
//! handle gets to are fields that never change, so they are known, too. A handle that comes from anywhere else is called.

use crate::compiler::access::field;
use crate::compiler::graph::{Graph, Op, Place, Slice, N};
use crate::compiler::leaf::is_leaf;
use crate::jvm::link::Found;
use crate::jvm::link::ABSTRACT;
use crate::jvm::{holds, Do, Element, Init, Ins, Jvm, Ty};

const IS_CONSTANT: &str = "java/lang/invoke/MethodHandleImpl.isCompileConstant(Ljava/lang/Object;)Z";
const PROFILE: &str = "java/lang/invoke/MethodHandleImpl.profileBoolean(Z[I)Z";
const HANDLE: &str = "java/lang/invoke/MethodHandle";
const SITE: &str = "java/lang/invoke/CallSite";
const TARGET: &str = "java/lang/invoke/CallSite.getTargetVolatile()Ljava/lang/invoke/MethodHandle;";

/// Classes whose final fields both compilers take for constants, once the object is one: the JDK's own that nobody changes
/// by reflection.
const TRUSTED: [&str; 3] = ["java/lang/invoke/", "java/lang/reflect/", "jdk/internal/reflect/"];

/// HotSpot's trusts these as well. Of the packages themselves, not of those below.
const TRUSTED_BY_C2: [&str; 4] =
    ["java/lang/", "jdk/internal/foreign/", "jdk/internal/foreign/layout/", "jdk/internal/vm/vector/"];

/// And those of every record, and of what `newUpdater` of these gives.
const UPDATERS: [&str; 4] = [
    "java/util/concurrent/atomic/AtomicIntegerFieldUpdater$AtomicIntegerFieldUpdaterImpl",
    "java/util/concurrent/atomic/AtomicLongFieldUpdater$CASUpdater",
    "java/util/concurrent/atomic/AtomicLongFieldUpdater$LockedUpdater",
    "java/util/concurrent/atomic/AtomicReferenceFieldUpdater$AtomicReferenceFieldUpdaterImpl",
];

impl Graph<'_> {
    /// The value of a final field of an object that the compiler knows.
    pub(super) fn constant_field(&self, jvm: &Jvm, s: Slice, e: Element, object: i64) -> Option<i64> {
        let Place::Field(k, at) = s.place else { return None };
        let class = &jvm.classes[k as usize];
        let is_in = |p: &&str| class.name.rfind('/').is_some_and(|n| class.name[..=n] == **p);
        let by_class = || {
            let is_known = class.is_hidden() || UPDATERS.contains(&&*class.name);
            is_known || class.file.as_ref().is_some_and(|f| f.record)
        };
        let is_trusted = TRUSTED.iter().any(is_in)
            || !self.by_statements
                && (by_class() || &*class.name != "java/lang/System" && TRUSTED_BY_C2.iter().any(is_in));
        let value = || e.loaded(self.memory.at(object as u64 + at as u64, e.size()));
        if s.fixed && is_trusted {
            return Some(value());
        }
        // C2 takes a `@Stable` one for a constant once it has a value.
        let name = &class.fields.iter().find(|f| f.at == at)?.name;
        let of = class.file.as_ref()?.fields.iter().find(|f| f.name == *name)?;
        (of.stable && !self.by_statements).then(value).filter(|v| *v != 0)
    }

    /// The target of a call site that the compiler knows. C2 takes it for a constant, also that of a volatile site, and the
    /// code is thrown away when the target is set. OpenJ9's code loads it.
    pub(super) fn target_of(&mut self, jvm: &Jvm, site: i64) -> Option<i64> {
        let target = field(jvm, self.memory, site, "target").filter(|t| *t != 0 && !self.by_statements)?;
        self.sites.insert(site);
        Some(target)
    }

    /// Whether it is a call by a `Field`, `Method` or `Constructor` that the compiler knows, and that was made accessible and used
    /// before. All that the JDK does for it is then taken in. One that wasn't made accessible stays a call: it looks at its
    /// caller, and at a volatile field, which nothing crosses either. OpenJ9 calls all of them.
    pub(super) fn is_reflection(&self, jvm: &Jvm, m: u32, of: &[N]) -> bool {
        let name = &*jvm.methods[m as usize].name;
        let accessor = match name.strip_prefix("java/lang/reflect/") {
            Some(n) if n.starts_with("Field.get") || n.starts_with("Field.set") => "overrideFieldAccessor",
            Some(n) if n.starts_with("Method.invoke(") => "methodAccessor",
            Some(n) if n.starts_with("Constructor.newInstance(") => "constructorAccessor",
            _ => return false,
        };
        let is_public = jvm.member_of(&jvm.methods[m as usize]).is_some_and(|f| f.forced);
        let Some(object) = of.first().and_then(|o| self.number(*o)).filter(|o| *o != 0) else { return false };
        let get = |name| field(jvm, self.memory, object, name).unwrap_or(0);
        let looks_at_caller = accessor == "methodAccessor" && get("callerSensitive") != -1;
        !self.by_statements && is_public && get("override") != 0 && get(accessor) != 0 && !looks_at_caller
    }

    /// What a branch between reflection and its target asks for, as its field is now, if the compiler knows the object:
    /// the other way has never been taken.
    pub(super) fn goes_now(&self, jvm: &Jvm, ins: Ins, of: &[N]) -> Option<bool> {
        let (Ins::If(how, _), [n]) = (ins, of) else { return None };
        let node = &self.nodes[*n];
        let Op::Load(Ins::GetField(_, _, e), Slice { place: Place::Field(k, at), .. }) = node.op else { return None };
        let object = self.number(*node.of.first()?).filter(|o| *o != 0)?;
        jvm.classes[k as usize]
            .name
            .starts_with("java/lang/reflect/")
            .then(|| holds(how, e.loaded(self.memory.at(object as u64 + at as u64, e.size())), 0))
    }

    /// Of a call by a site that has been linked: the form's code, whose arguments then have what the site is linked to. The
    /// handle, or what the site is linked to, is a constant.
    pub(super) fn form_for(&mut self, jvm: &Jvm, ins: Ins, of: &mut Vec<N>) -> Option<u32> {
        let (Ins::Linked(m, with) | Ins::LinkedOn(m, with)) = ins else { return None };
        let is_form = |m: u32| jvm.member_of(&jvm.methods[m as usize]).is_some_and(|f| f.of_form);
        // C2 goes on through a site to its target.
        let is_handle = |o: i64| {
            let is_a = |name: &str| {
                jvm.class_names.get(name).is_some_and(|h| jvm.object(o).is_ok_and(|o| jvm.is_a(o.class, *h)))
            };
            is_a(HANDLE) || !self.by_statements && is_a(SITE)
        };
        let on = match ins {
            Ins::LinkedOn(..) => self.number(*of.first()?)?,
            _ => with,
        };
        if !is_form(m) || !is_handle(on) {
            return None;
        }
        if with != 0 {
            of.push(self.constant(with));
        }
        Some(m)
    }

    /// Whether a method is always taken in: of the code between a handle and what it calls, all that is the JDK's.
    pub(super) fn is_sure(&self, jvm: &Jvm, part: usize, m: u32) -> bool {
        let is_forced = |m: u32| jvm.member_of(&jvm.methods[m as usize]).is_some_and(|f| f.of_form || f.forced);
        let is_jdks = |m: u32| jvm.is_jdks(jvm.methods[m as usize].class);
        let is_small = jvm.methods[m as usize].code.len() < 5;
        let is_accessor = !self.by_statements && is_an_accessors(&jvm.methods[m as usize].name);
        self.parts[part].is_between && is_jdks(m) && (is_forced(m) || is_small || is_accessor)
    }

    /// Whether loads pass the call: see `leaf.rs`. C2 also leaves out an object for a number that is made between a handle
    /// or reflection and its target and that is then only asked for the number. Here it is made, and loads pass that.
    pub(super) fn is_passed(&self, jvm: &Jvm, part: usize, ins: Ins) -> bool {
        let boxes =
            |m: u32| !self.by_statements && self.parts[part].is_between && is_box(&jvm.methods[m as usize].name);
        is_leaf(jvm, ins) || matches!(ins, Ins::Call(m) if boxes(m))
    }

    /// In place of a call of the JVM's own that goes on to another method: the call of that, and what it is given. And in
    /// place of one that depends on the object, if the compiler knows that.
    pub(super) fn behind(&self, jvm: &Jvm, ins: Ins, of: &[N]) -> Option<(Ins, u32, Vec<N>)> {
        if let Ins::CallVirtual(selector, _) = ins {
            let m = jvm.virtual_method(self.number(*of.first()?).filter(|o| *o != 0)?, selector).ok()?;
            let is_there = jvm.methods[m as usize].flags & ABSTRACT == 0;
            return is_there.then(|| (Ins::CallDirect(m), m, of.to_vec()));
        }
        let (Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _)) = ins else { return None };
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

    /// The class of which `Unsafe` is asked for a new object, if the compiler knows it: made as by `new` in bytecode.
    pub(super) fn class_to_make(&self, jvm: &Jvm, m: u32, of: &[N]) -> Option<u32> {
        let is_it = !self.by_statements
            && jvm.methods[m as usize].name.starts_with("jdk/internal/misc/Unsafe.allocateInstance(");
        let mirror = self.number(*of.get(1)?).filter(|c| is_it && *c != 0)?;
        let c = jvm.classes.iter().position(|k| k.mirror == mirror)?;
        (jvm.classes[c].init == Init::Done && jvm.classes[c].flags & ABSTRACT == 0).then_some(c as u32)
    }

    /// What the compiler has in place of a call of a method that is there for it.
    pub(super) fn instead_of(&mut self, jvm: &Jvm, m: u32, of: &[N]) -> Option<N> {
        match &*jvm.methods[m as usize].name {
            IS_CONSTANT => Some(self.constant(self.number(of[0]).is_some() as i64)),
            TARGET => self.target_of(jvm, self.number(of[0]).filter(|s| *s != 0)?).map(|t| self.constant(t)),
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

/// Whether the field is the target of a call site. The JDK has it as final, and sets it all the same.
pub(super) fn is_target(jvm: &Jvm, class: u32, at: u32) -> bool {
    let class = &jvm.classes[class as usize];
    &*class.name == SITE && class.fields.iter().any(|f| f.at == at && &*f.name == "target")
}

/// Makes an object for a number.
fn is_box(name: &str) -> bool {
    const OF: [&str; 8] = ["Integer", "Long", "Boolean", "Byte", "Character", "Short", "Float", "Double"];
    let of = name.strip_prefix("java/lang/").and_then(|n| n.split_once(".valueOf("));
    of.is_some_and(|(class, given)| OF.contains(&class) && !given.starts_with('L'))
}

/// What a call by reflection comes through, once it has been made before. All of it is small.
fn is_an_accessors(name: &str) -> bool {
    let Some((class, method)) = name.split('(').next().and_then(|n| n.rsplit_once('.')) else { return false };
    let is_access = |m: &str| m.starts_with("get") || m.starts_with("set");
    match class {
        "java/lang/reflect/Field" => method == "getOverrideFieldAccessor",
        "java/lang/reflect/Method" => method == "isCallerSensitive",
        // Also behind a handle of a constructor.
        "java/lang/invoke/DirectMethodHandle" => method == "allocateInstance",
        "java/lang/reflect/Constructor" => method == "newInstanceWithCaller",
        "jdk/internal/reflect/DirectConstructorHandleAccessor" => matches!(method, "newInstance" | "invokeImpl"),
        "jdk/internal/reflect/DirectMethodHandleAccessor" => {
            matches!(method, "invoke" | "invokeImpl" | "isStatic" | "checkReceiver")
        }
        "jdk/internal/reflect/AccessorUtils" => method == "checkArgumentCount",
        _ => {
            class.starts_with("jdk/internal/reflect/")
                && class.ends_with("FieldAccessorImpl")
                && (is_access(method) || matches!(method, "ensureObj" | "isStatic" | "isReadOnly" | "isFinal"))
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
