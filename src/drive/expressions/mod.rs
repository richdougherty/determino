//! An expression of Java's, for whoever looks at a thread that stands still: a debugger's watch, or a breakpoint's condition.
//!
//! A real compiler compiles it, and the program's JVM runs what that made, on the thread itself, in a copy of the world or here. So
//! it means what it means in Java, where the thread stands: its variables, the members of its class and of those around it, and
//! their type parameters. Java hides private members from other classes. Here the expression can use them, and so that no cast is
//! needed a variable can also be taken for what its object is; but only if Java itself refuses the expression.
//!
//! How it is done: the source is a class that extends the one of the thread's call, within others that extend the ones around that.
//! It is compiled against stubs of the program's classes, which the compiler asks for, and then turned into one
//! static method that is given the object and the variables.

mod compiled;
mod compiler;
mod program;
mod scope;
mod stubs;
mod types;

use crate::drive::change::Given;
use crate::drive::inspect::{read, Inspects};
use crate::drive::point::parted;
use crate::drive::{Invocation, Invoked, NotInvoked, On, Policy, Value, Who};
use crate::jvm::classfile::ClassFile;
use crate::jvm::loaders::{plain, told};
use crate::jvm::{Element, Jvm};
use crate::memory::Order;
use crate::os::Body;
use crate::world::{Step, World};
use compiled::{Compiled, METHOD};
use compiler::{ExpressionCompiler, Found, Holds, Job, Wants};
use program::Program;
use scope::{around, is_name, type_of_object, Form, Scope, Variable};
use std::hash::{DefaultHasher, Hash, Hasher};
use std::sync::{Arc, Mutex, PoisonError};
use stubs::{Opens, Stub, STATIC};

/// A value, and its type as Java has it: `int`, `java.lang.String`, `int[]`; of an object its class, and `void` of a call that
/// gives nothing.
#[derive(Clone, PartialEq, Debug)]
pub struct Evaluated {
    pub type_name: String,
    pub value: Value,
    /// It is an object that is only in the world as it is now, or has been changed there: either is for whoever evaluated it in a
    /// copy to know.
    pub is_new: bool,
}

/// What a name stands for that whoever asks gives.
#[derive(Clone, PartialEq, Debug)]
pub enum Named {
    Value(Given),
    /// What the call has in this slot, as a variable with this descriptor: of a method whose class file doesn't name its variables.
    Slot(u16, String),
}

/// What may be used: as Java has it, with the private members of the class itself and of those around it, or all.
const KINDS: [&str; 2] = ["java", "all"];

/// The one that this process has: what it knows is of use to all worlds.
static COMPILER: Mutex<Option<ExpressionCompiler>> = Mutex::new(None);

/// The version of the Eclipse compiler for Java that determino is tested with.
pub const COMPILER_VERSION: &str = "3.47.0";

/// Expressions are compiled with this one from now on: the Eclipse compiler for Java, `org.eclipse.jdt:ecj`, as its jar.
pub fn use_expression_compiler(jar: Vec<u8>) {
    *COMPILER.lock().unwrap_or_else(PoisonError::into_inner) = Some(ExpressionCompiler::new(jar));
}

/// The one of this computer: the jar that `DETERMINO_ECJ` names, or else Maven's.
fn of_this_computer() -> Result<ExpressionCompiler, String> {
    let file = format!("ecj-{COMPILER_VERSION}.jar");
    let path = format!("org/eclipse/jdt/ecj/{COMPILER_VERSION}/{file}");
    if let Some(named) = std::env::var_os("DETERMINO_ECJ") {
        let named = std::path::PathBuf::from(named);
        let jar = std::fs::read(&named).map_err(|e| format!("DETERMINO_ECJ is {}: {e}", named.display()))?;
        return Ok(ExpressionCompiler::new(jar));
    }
    let home = std::env::var_os("HOME").or_else(|| std::env::var_os("USERPROFILE"));
    let of_maven = home.map(|h| std::path::Path::new(&h).join(".m2/repository").join(&path));
    of_maven.and_then(|f| std::fs::read(f).ok()).map(ExpressionCompiler::new).ok_or_else(|| {
        if cfg!(target_family = "wasm") {
            return format!(
                "Java expressions need the Eclipse compiler for Java: give the contents of \
                 https://repo.maven.apache.org/maven2/{path} to useExpressionCompiler"
            );
        }
        format!(
            "Java expressions need the Eclipse compiler for Java. Download https://repo.maven.apache.org/maven2/{path} and set \
             DETERMINO_ECJ to the file, or run `mvn dependency:get -Dartifact=org.eclipse.jdt:ecj:{COMPILER_VERSION}`"
        )
    })
}

impl World {
    /// Evaluates an expression in a thread's call; the innermost is 0. `names` are more that it can use, and come first. If it can't
    /// be: why, and nothing has changed. If it can, what methods did stays: evaluate on a copy to leave the world as it is.
    pub fn evaluate(
        &mut self,
        who: Who,
        call: usize,
        text: &str,
        names: &[(String, Named)],
    ) -> Result<Evaluated, String> {
        if text.trim().is_empty() {
            return Err("expected an expression".into());
        }
        // Most are only a variable's name, for which nothing needs to be compiled.
        if let Some(v) = self.variable(who, call, text.trim(), names) {
            return v;
        }
        let mut compiler = COMPILER.lock().unwrap_or_else(PoisonError::into_inner);
        let compiler = match &mut *compiler {
            Some(c) => c,
            none => none.insert(of_this_computer()?),
        };
        let before = self.clone();
        let mut done = self.evaluated(compiler, who, call, text, names);
        match &mut done {
            Ok(Evaluated { value: Value::Reference(r), is_new, .. }) if *r != 0 => {
                let was = before.jvm(who.0, who.1).is_some_and(|j| j.class_of(*r).is_ok());
                *is_new = !was || self.changes_since(&before).changes_what_was();
            }
            Ok(_) => {}
            Err(_) => *self = before,
        }
        done
    }

    /// What a variable has, if that is all that is asked for.
    fn variable(
        &mut self,
        who: Who,
        call: usize,
        name: &str,
        names: &[(String, Named)],
    ) -> Option<Result<Evaluated, String>> {
        if let Some((_, given)) = names.iter().find(|n| n.0 == name) {
            let (_, descriptor, slots) = match self.given(who, call, name, given) {
                Ok(v) => v,
                Err(e) => return Some(Err(e)),
            };
            return Some(self.typed(who, &descriptor, slots[0]));
        }
        let here = self.calls(who).into_iter().nth(call)?;
        let which = here.names.iter().position(|n| n.0 == name)?;
        let v = *here.locals.get(here.names[which].1 as usize)?;
        Some(self.typed(who, &here.descriptors[which], v))
    }

    fn evaluated(
        &mut self,
        compiler: &mut ExpressionCompiler,
        who: Who,
        call: usize,
        text: &str,
        names: &[(String, Named)],
    ) -> Result<Evaluated, String> {
        let given = names.iter().map(|(name, v)| self.given(who, call, name, v)).collect::<Result<Vec<_>, _>>()?;
        let (class, compiled, arguments) = self.compiled(compiler, who, call, text, given)?;
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        let crate::os::Program::Jvm(jvm) = &mut process.program else { return Err("no JVM".into()) };
        let mut last = 0;
        for bytes in &compiled.classes {
            last = jvm.define_trusted(bytes, class)?;
        }
        let is = |m: &u32| parted(&jvm.methods[*m as usize].name).1 == METHOD;
        let mut of_class = (0..jvm.methods.len() as u32).rev().filter(|m| jvm.methods[*m as usize].class == last);
        let method = of_class.find(is).ok_or("the compiled expression has no method")?;
        let call = Invocation {
            method,
            on: On::Nothing,
            arguments,
            is_virtual: false,
            alone: true,
            policy: Policy::default(),
        };
        let did = self.invoke(who, &call);
        self.stores_arrive(who)?;
        match did {
            Ok((Invoked::Returned(v), _)) => self.value_of(who, &compiled.gives, v),
            Ok((Invoked::Threw(e), _)) => Err(self.thrown(who, e)),
            Err(NotInvoked::NotStopped | NotInvoked::Wrong) => {
                Err("an expression can't be evaluated while the thread is waiting or within an operation".into())
            }
            Err(NotInvoked::Unfinished(why)) => Err(format!(
                "the expression did not end while other threads were suspended{}",
                why.map_or(String::new(), |w| format!(": {w}"))
            )),
        }
    }

    /// A name that whoever asks gives: an object, or a number.
    fn given(&mut self, who: Who, call: usize, name: &str, v: &Named) -> Result<(String, String, Vec<i64>), String> {
        let of = (who.0, who.1);
        if !is_name(name) {
            return Err(format!("{name} is not a name that a variable can have"));
        }
        let v = match v {
            Named::Value(v) => v,
            Named::Slot(slot, descriptor) => return self.in_slot(who, call, name, *slot, descriptor),
        };
        let (descriptor, v) = match v {
            Given::Text(t) => ("Ljava/lang/String;", self.makes_text(of, t)?),
            Given::Bytes(b) => ("[B", self.makes_bytes(of, b)?),
            Given::Value(Value::Truth(b)) => ("Z", *b as i64),
            Given::Value(Value::Char(c)) => ("C", *c as i64),
            Given::Value(Value::Whole(n)) => (if i32::try_from(*n).is_ok() { "I" } else { "J" }, *n),
            Given::Value(Value::Float(f)) => ("D", f.to_bits() as i64),
            Given::Value(Value::Reference(r)) => ("Ljava/lang/Object;", *r),
        };
        Ok((name.into(), descriptor.into(), slots(descriptor, v)))
    }

    /// A variable by its slot. A wrong descriptor must not make a number an address.
    fn in_slot(
        &self,
        who: Who,
        call: usize,
        name: &str,
        slot: u16,
        descriptor: &str,
    ) -> Result<(String, String, Vec<i64>), String> {
        if !is_descriptor(descriptor) {
            return Err(format!(
                "{name}: {descriptor:?} is not the descriptor of a type, such as I or Ljava/lang/String;"
            ));
        }
        let here = self.calls(who).into_iter().nth(call).ok_or("thread is not in that call")?;
        let last = slot as usize + slots(descriptor, 0).len() - 1;
        if last >= here.locals.len() {
            return Err(format!(
                "{name}: the call has {} slots, and no {descriptor} in slot {slot}",
                here.locals.len()
            ));
        }
        let v = here.locals[slot as usize];
        let jvm = self.jvm(who.0, who.1).ok_or("no JVM")?;
        // A slot doesn't say what it holds. What can't be of the type is told.
        let fits = match descriptor {
            "Z" => matches!(v, 0 | 1),
            "B" => i8::try_from(v).is_ok(),
            "S" => i16::try_from(v).is_ok(),
            "C" => u16::try_from(v).is_ok(),
            "I" => i32::try_from(v).is_ok(),
            "F" => i32::try_from(v).is_ok() || u32::try_from(v).is_ok(),
            "J" | "D" => true,
            _ => v == 0 || is_of(jvm, v, descriptor),
        };
        if !fits {
            return Err(format!("{name}: slot {slot} holds no {descriptor}"));
        }
        Ok((name.into(), descriptor.into(), slots(descriptor, v)))
    }

    /// The class beside which it is to be defined, what to define, and what to give the method.
    fn compiled(
        &self,
        compiler: &mut ExpressionCompiler,
        who: Who,
        call: usize,
        text: &str,
        given: Vec<(String, String, Vec<i64>)>,
    ) -> Result<(u32, Arc<Compiled>, Vec<i64>), String> {
        let (jvm, disk) = (self.jvm(who.0, who.1).ok_or("no JVM")?, &self.machines[who.0 as usize].disk);
        let absent = "thread is not in that call";
        let Some(Body::Jvm(thread)) =
            self.process_of((who.0, who.1)).and_then(|p| p.threads.get(who.2)).map(|t| &t.body)
        else {
            return Err(absent.into());
        };
        let frame = thread.frames.iter().rev().nth(call).ok_or(absent)?;
        let method = &jvm.methods[frame.method as usize];
        let (class, file) = (method.class, jvm.classes[method.class as usize].file.as_ref());
        let (member, file) = method.member.zip(file).ok_or("thread is in code that has no source")?;
        let program = Program::new(jvm, disk, class);
        let mut scope = self.scope(&program, who, call, file, member, given)?;

        let main = jvm.class_names.get(&*jvm.main.replace('.', "/")).copied();
        let of_main = main.and_then(|c| Some((c, jvm.classes[c as usize].file.as_ref()?)));
        let view = compiler.view_of(of_main.map_or(file, |m| m.1));
        let compiled = compiles(compiler, &program, &scope, view, text);
        let arguments = |s: Scope| s.this.into_iter().chain(s.variables.into_iter().flat_map(|v| v.slots)).collect();
        // No class of the JDK's knows the program's. There the expression can be about the program as well, as in its main class.
        let (Err(_), Some((class, file)), true) = (&compiled, of_main, program.of_the_jdk(&file.name).is_some()) else {
            return Ok((class, compiled?, arguments(scope)));
        };
        let program = Program::new(jvm, disk, class);
        let variables = std::mem::take(&mut scope.variables);
        scope = Scope::new(&program, around(&program, file), None, Default::default());
        scope.variables = variables;
        let there = compiles(compiler, &program, &scope, view, text);
        Ok((class, there.or(compiled)?, arguments(scope)))
    }

    fn scope(
        &self,
        program: &Program,
        who: Who,
        call: usize,
        file: &Arc<ClassFile>,
        member: u32,
        given: Vec<(String, String, Vec<i64>)>,
    ) -> Result<Scope, String> {
        let (jvm, member) = (program.jvm, &file.methods[member as usize]);
        let calls = self.calls(who);
        let here = calls.get(call).ok_or("thread is not in that call")?;
        let signature = |n: u16| file.text(n).ok().filter(|_| n != 0);
        let named = |n: &str| program.named(n);
        let parameters = signature(member.signature).and_then(|s| types::parameters(s, &named)).unwrap_or_default();
        let this = (member.flags & STATIC == 0).then(|| here.locals.first().copied().unwrap_or(0));
        let mut scope = Scope::new(program, around(program, file), this, parameters);
        let known = scope.type_variables(program);
        let mut add = |name: String, descriptor: &str, generic: Option<&str>, slots: Vec<i64>| {
            if !is_name(&name) || scope.variables.iter().any(|v| v.name == name) {
                return;
            }
            let plain_type = |d: &str| types::of_signature(&plain(d), &named, &mut vec![]);
            let Some(simple) = plain_type(descriptor) else { return };
            let mut used = vec![];
            let declared = generic.and_then(|g| types::of_signature(g, &named, &mut used));
            let declared =
                declared.filter(|_| used.iter().all(|v| known.contains(v))).unwrap_or_else(|| simple.clone());
            let is_object = matches!(descriptor.as_bytes()[0], b'L' | b'[');
            // One that is hidden has no name.
            let class = jvm.class_of(slots[0]).ok().filter(|c| is_object && slots[0] != 0 && !c.is_hidden());
            let actual = class.and_then(|c| plain_type(&type_of_object(&c.name))).unwrap_or(simple);
            scope.variables.push(Variable { name, declared, actual, slots });
        };
        given.into_iter().for_each(|(name, descriptor, slots)| add(name, &descriptor, None, slots));
        for ((name, slot), descriptor) in here.names.iter().zip(&here.descriptors) {
            let v = here.locals.get(*slot as usize).copied().unwrap_or(0);
            let generic = member.code.as_ref().zip(here.bytecode).and_then(|(c, at)| {
                let is = |s: &&[u16; 4]| s[2] == *slot && at >= s[0] && at as u32 <= s[0] as u32 + s[1] as u32;
                signature(c.signatures.iter().find(is)?[3])
            });
            add(name.clone(), descriptor, generic, slots(descriptor, v));
        }
        // What a class within a method uses of that one's variables.
        if let Some(this) = scope.this.filter(|o| *o != 0) {
            for f in file.fields.iter().filter(|f| f.name.starts_with("val$")) {
                let Some(at) = jvm.address_in(this, &f.name) else { continue };
                let each = Element::of(&f.descriptor);
                let v = each.loaded(self.newest((who.0, who.1), who.2, at, each.size()));
                add(f.name[4..].into(), &f.descriptor, signature(f.signature), slots(&f.descriptor, v));
            }
        }
        Ok(scope)
    }

    /// What the method gave: an object that the JVM made of a number is that number.
    fn value_of(&self, who: Who, gives: &str, v: i64) -> Result<Evaluated, String> {
        if gives == VOID {
            return Ok(Evaluated { type_name: "void".into(), value: Value::Reference(0), is_new: false });
        }
        if matches!(gives.as_bytes().first(), None | Some(b'L' | b'[')) {
            return self.typed(who, gives, v);
        }
        let jvm = self.jvm(who.0, who.1).ok_or("no JVM")?;
        let at = jvm.address_in(v, "value").ok_or("the value of an expression is missing")?;
        let each = Element::of(gives);
        self.typed(who, gives, each.loaded(self.newest((who.0, who.1), who.2, at, each.size())))
    }

    /// A value of a variable of this type: an object's is its class.
    fn typed(&self, who: Who, descriptor: &str, v: i64) -> Result<Evaluated, String> {
        if matches!(descriptor.as_bytes().first(), None | Some(b'L' | b'[')) {
            let jvm = self.jvm(who.0, who.1).ok_or("no JVM")?;
            let type_name = match v {
                0 => "null".into(),
                _ => jvm.class_of(v).map(|c| told(&c.name)).map_err(|_| format!("no object at {v}"))?,
            };
            return Ok(Evaluated { type_name, value: Value::Reference(v), is_new: false });
        }
        let type_name = types::of_signature(descriptor, &|n| n.into(), &mut vec![]).unwrap_or_default();
        Ok(Evaluated { type_name, value: read(Element::of(descriptor), descriptor, v), is_new: false })
    }

    /// What the thread's next load would give, its own store that others can't see yet too.
    fn newest(&self, of: (u32, u32), t: u32, at: u64, size: u8) -> i64 {
        let memory = &self.machines[of.0 as usize].processes[of.1 as usize].memory;
        memory.next_load(t, at, size, Order::Plain, at as i64).unwrap_or_else(|| memory.at(at, size))
    }

    /// What the thread stored is in memory now, where whoever reads the value looks.
    fn stores_arrive(&mut self, (m, p, t): Who) -> Result<(), String> {
        while self.step(Step::Drain(m, p, t)).map_err(|s| s.0)? {}
        Ok(())
    }

    /// What the exception says of itself.
    fn thrown(&mut self, who: Who, e: i64) -> String {
        let of_throwable = |m: &crate::jvm::Method, j: &Jvm| {
            parted(&m.name).1 == "toString" && &*j.classes[m.class as usize].name == "java/lang/Throwable"
        };
        let method = self.jvm(who.0, who.1).and_then(|j| j.methods.iter().position(|m| of_throwable(m, j)));
        let call = method.map(|m| Invocation {
            method: m as u32,
            on: On::Object(e),
            arguments: vec![],
            is_virtual: true,
            alone: true,
            policy: Policy::default(),
        });
        let text = match call.map(|c| self.invoke(who, &c)) {
            Some(Ok((Invoked::Returned(text), _))) => text,
            _ => 0,
        };
        let drained = self.stores_arrive(who);
        let process = drained.ok().and_then(|_| self.process_of((who.0, who.1)));
        let Some(process) = process else { return String::new() };
        let Some(jvm) = process.jvm() else { return String::new() };
        let class = || jvm.class_of(e).map_or(String::new(), |c| told(&c.name));
        jvm.java_text(text, &process.memory).unwrap_or_else(class)
    }
}

/// In place of the type of an expression that has none.
const VOID: &str = "V";

/// Whether it is the descriptor of one type that a variable can have.
fn is_descriptor(d: &str) -> bool {
    let of = d.trim_start_matches('[');
    let is_class = |name: &str| !name.is_empty() && !name.contains([';', '[', '.']);
    matches!(of, "B" | "C" | "D" | "F" | "I" | "J" | "S" | "Z")
        || of.strip_prefix('L').and_then(|c| c.strip_suffix(';')).is_some_and(is_class)
}

/// Whether an object begins there that a variable of this type can have.
fn is_of(jvm: &Jvm, v: i64, descriptor: &str) -> bool {
    let Ok(o) = jvm.object(v) else { return false };
    let class = &jvm.classes[o.class as usize];
    let name = descriptor.strip_prefix('L').map_or(descriptor, |d| &d[..d.len() - 1]);
    o.at == v as u64
        && (class.all.iter().any(|c| plain(&jvm.classes[*c as usize].name) == name)
            || jvm.class_names.get(name).is_some_and(|c| jvm.is_a(o.class, *c)))
}

/// A long and a double have two slots.
fn slots(descriptor: &str, v: i64) -> Vec<i64> {
    if matches!(descriptor, "J" | "D") {
        vec![v, 0]
    } else {
        vec![v]
    }
}

/// First as Java has it. Only if that refuses it, with all members, and then with the variables as what their objects are.
fn compiles(
    compiler: &mut ExpressionCompiler,
    program: &Program,
    scope: &Scope,
    view: u64,
    text: &str,
) -> Result<Arc<Compiled>, String> {
    let known = (
        view,
        scope.source(program, "", text, Form::Value, true) + &scope.source(program, "", text, Form::Value, false),
    );
    if let Some(found) = compiler.known.get(&known) {
        return found.clone();
    }
    let mut hash = DefaultHasher::new();
    known.1.hash(&mut hash);
    let own = &scope.around[scope.around.len() - 1].name;
    let package = own.rsplit_once('/').map_or(String::new(), |p| format!("{}/", p.0));
    let differs = scope.variables.iter().any(|v| v.actual != v.declared);
    let mut says = String::new();
    let mut found = None;
    for (way, (kind, by_object)) in [("java", false), ("all", false), ("all", true)].into_iter().enumerate() {
        if by_object && !differs {
            continue;
        }
        // Each has its own name, so that one is never taken for the other.
        let name = format!("{package}Expression_{:016x}", hash.finish() ^ way as u64);
        let (made, errors) = tries(compiler, program, scope, view, text, &name, kind, by_object)?;
        if let Some(made) = made {
            found = Some(made);
            break;
        }
        // What it says of a private member would be wrong, as it can be used. And what it says of types is as they are declared.
        if !by_object {
            says = errors;
        }
    }
    let found = found.map(Arc::new).ok_or(says);
    compiler.known.insert(known, found.clone());
    found
}

/// Compiles it in one way: what it made, or the messages.
#[allow(clippy::too_many_arguments)]
fn tries(
    compiler: &mut ExpressionCompiler,
    program: &Program,
    scope: &Scope,
    view: u64,
    text: &str,
    name: &str,
    kind: &str,
    by_object: bool,
) -> Result<(Option<Compiled>, String), String> {
    let all = kind == KINDS[1];
    let jdk = program.disk.jdk.as_ref().ok_or("no JDK")?;
    let mut find = |wants: Wants| match wants {
        Wants::Class(n) => {
            if let Some(stub) = scope.stub(n, name, all) {
                return (Holds::Once, Found::Class(stub));
            }
            let shares = scope.shares(n);
            let opens = match all {
                true => Opens::All,
                false if shares => Opens::Private,
                false => Opens::Nothing,
            };
            // What stays hidden depends on the place.
            let hides = scope.hides(n).filter(|_| opens != Opens::Nothing);
            let stub = |file: &ClassFile| Stub { file, opens, extended_by: None, outer: None, hides }.bytes();
            let holds = |holds| if shares || hides.is_some() { Holds::Once } else { holds };
            if let Some(file) = program.of_the_jdk(n) {
                return (holds(Holds::Always), Found::Class(stub(&file)));
            }
            match program.of_the_program(n) {
                Some(file) => (holds(Holds::Program), Found::Class(stub(&file))),
                // It can still be loaded, by a loader that makes it.
                None => (Holds::Once, Found::Nothing),
            }
        }
        Wants::Package(n) if program.jdk_has_package(n) => (Holds::Always, Found::Package),
        Wants::Package(n) if program.has_package(n) => (Holds::Program, Found::Package),
        Wants::Package(_) => (Holds::Once, Found::Nothing),
    };
    let mut first = None;
    let mut form = Form::Value;
    loop {
        let source = scope.source(program, name, text, form, by_object);
        let around = &scope.of_the_place();
        let job = Job { jdk, kind, view, version: program.jvm.version.0, name, around, source: &source };
        let errors = match compiler.compile(&job, &mut find)? {
            Ok(files) => {
                let mut made =
                    compiled::of(files, &scope.extends(name), &format!("{name}_it"), &|method, descriptor| {
                        scope.above(program, method, descriptor)
                    })?;
                if form == Form::Void {
                    made.gives = VOID.into();
                }
                return Ok((Some(made), String::new()));
            }
            Err(errors) => errors,
        };
        let has = |word: &str| errors.iter().any(|e| e.contains(word));
        let next = match form {
            Form::Value if has("'null'") => Some(Form::Null),
            Form::Value if has("'void'") => Some(Form::Void),
            Form::Value | Form::Null | Form::Void => None,
        };
        // After a syntax error the others are of what the compiler made of it.
        let error = errors.iter().find(|e| e.starts_with("Syntax error")).or(errors.first());
        let says = scope.message(program, name, error.map_or("the compiler refuses it", |e| e.trim_end()));
        let says = first.get_or_insert(says);
        match next {
            Some(next) => form = next,
            None => return Ok((None, says.clone())),
        }
    }
}
