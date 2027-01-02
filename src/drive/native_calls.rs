//! Native methods and C functions that a script plays: it has the call and its arguments, uses memory outside the heap as the
//! library's code would, and says what the method returns or throws. The thread stands in the call meanwhile ([`Request::Native`]), for as
//! long as the script likes, and others can go on.
//!
//! What the script loads and stores is the thread's, and is looked at like Java's own (`os/native_memory.rs`). Each load and store
//! of a script's is one, however long, and seen by all at once.

use crate::drive::change::Given;
use crate::drive::inspect::{typed, Value};
use crate::drive::Who;
use crate::guest::{Answer, Bytes, Request, Stop};
use crate::jvm::libraries::{Called, JavaTarget};
use crate::jvm::link::types;
use crate::jvm::native::foreign::{about, function, Foreign, Scalar, STRUCT};
use crate::jvm::native_memory::Site;
use crate::jvm::{Element, Ins, Jvm, Thread};
use crate::memory::width::ByteOrder;
use crate::memory::Memory;
use crate::os::{Body, Program};
use crate::world::World;

/// What the script is asked for.
#[derive(Clone, PartialEq, Debug)]
pub enum Asked {
    /// To do a native method.
    Method,
    /// To do a C function that Java calls: its library, as the script named that. It has a name, and no class.
    Function { library: String },
    /// Whether that library has a function of this name, which the program looks for.
    Symbol { library: String },
}

/// The type of an argument or a result of a C function.
#[derive(Clone, PartialEq, Debug)]
enum Type {
    One(Scalar),
    Struct(Vec<Type>),
}

impl Type {
    /// What stands at this address: one of our numbers, or a struct as Java wrote it, a `ffi_type` of C's.
    fn at(at: u64, memory: &Memory, pointer: u8) -> Option<Type> {
        if let Some(s) = Scalar::of(at) {
            return Some(Type::One(s));
        }
        // How long it is, 2 bytes for how it is aligned, 2 for what it is, and where the list of its fields is, which ends with 0.
        let p = pointer as u64;
        if memory.at(at + p + 2, 2) != STRUCT {
            return None;
        }
        let list = address(memory, at + (p + 4).next_multiple_of(p), pointer);
        let each = (0..).map(|n| address(memory, list + n * p, pointer)).take_while(|t| *t != 0);
        each.map(|t| Type::at(t, memory, pointer)).collect::<Option<_>>().map(Type::Struct)
    }

    /// How many bytes it has, and what its address is a multiple of. `most`: the largest such for a long.
    fn size(&self, pointer: u8, most: u64) -> (u64, u64) {
        match self {
            Type::One(s) => (s.size(pointer) as u64, (s.size(pointer) as u64).clamp(1, most)),
            Type::Struct(all) => {
                let (mut size, mut aligned) = (0u64, 1);
                for (n, a) in all.iter().map(|t| t.size(pointer, most)) {
                    size = size.next_multiple_of(a) + n;
                    aligned = aligned.max(a);
                }
                (size.next_multiple_of(aligned), aligned)
            }
        }
    }

    fn descriptor(&self) -> &'static str {
        match self {
            Type::One(s) => s.descriptor(),
            Type::Struct(_) => Scalar::Pointer.descriptor(),
        }
    }

    /// One that begins there.
    fn value(&self, at: u64, memory: &Memory, pointer: u8, most: u64) -> Argument {
        match self {
            Type::One(Scalar::Pointer) => Argument::Value(Value::Whole(address(memory, at, pointer) as i64)),
            Type::One(s) => {
                let v = memory.at(at, s.size(pointer));
                let v = Element::of(s.descriptor()).cut(if *s == Scalar::Int { v as i32 as i64 } else { v });
                Argument::Value(typed(s.descriptor(), v))
            }
            Type::Struct(_) => Argument::Struct(bytes(memory, at, self.size(pointer, most).0)),
        }
    }
}

fn address(memory: &Memory, at: u64, pointer: u8) -> u64 {
    let v = memory.at(at, pointer) as u64;
    if pointer == 4 {
        v as u32 as u64
    } else {
        v
    }
}

fn bytes(memory: &Memory, at: u64, count: u64) -> Vec<u8> {
    (at..at + count).map(|a| memory.at(a, 1) as u8).collect()
}

/// What a method or function is given.
#[derive(Clone, PartialEq, Debug)]
pub enum Argument {
    Value(Value),
    /// A C function's struct, by value.
    Struct(Vec<u8>),
}

/// A native method or C function that a thread is in.
#[derive(Clone, PartialEq, Debug)]
pub struct NativeCall {
    pub asked: Asked,
    pub class: String,
    pub method: String,
    pub descriptor: String,
    /// The object, or 0: the method is static.
    pub on: i64,
    pub arguments: Vec<Argument>,
    /// The method has called Java, and that call is over.
    pub back: Option<Back>,
}

/// How a call of Java by native code ended.
#[derive(Clone, PartialEq, Debug)]
pub enum Back {
    /// Null of a method that returns nothing.
    Returned(Argument),
    /// This exception, which is the native code's to deal with.
    Threw(i64),
}

/// The frame of the native method that the thread is in, and whether a call of Java's is over that stands on it: whether it threw.
fn native_frame(jvm: &Jvm, thread: &Thread) -> Option<(usize, Option<bool>)> {
    let n = thread.frames.len().checked_sub(1)?;
    let f = &thread.frames[n];
    match *jvm.methods[f.method as usize].code.get(f.at as usize)? {
        Ins::Foreign(Foreign::CameBack { threw }) => Some((n - 1, Some(threw))),
        i => jvm.is_played(i, thread).then_some((n, None)),
    }
}

impl World {
    /// The program finds a library of this name from now on, and the script has the native methods of its classes.
    pub fn plays_library(&mut self, (m, p): (u32, u32), name: &str) -> Result<(), String> {
        let machine = self.machines.get_mut(m as usize).ok_or("there is no such machine")?;
        let Some(Program::Jvm(jvm)) = machine.processes.get_mut(p as usize).map(|p| &mut p.program) else {
            return Err("there is no JVM".into());
        };
        jvm.plays_library(name);
        // Also once the machine is switched on again.
        if let Some((_, Program::Jvm(jvm))) = machine.starts.get_mut(p as usize) {
            jvm.plays_library(name);
        }
        Ok(())
    }

    /// The native method that the thread is in and that waits for the script.
    pub fn native_call(&self, who: Who) -> Option<NativeCall> {
        let process = self.process_of((who.0, who.1))?;
        let (Program::Jvm(jvm), Body::Jvm(thread)) = (&process.program, &process.threads.get(who.2)?.body) else {
            return None;
        };
        if process.ended.is_some() {
            return None;
        }
        let (n, over) = native_frame(jvm, thread)?;
        let back = match over {
            None => None,
            Some(threw) => Some(came_back(jvm, thread, threw, &process.memory)?),
        };
        let f = &thread.frames[n];
        let m = &jvm.methods[f.method as usize];
        if *m.code.get(f.at as usize)? != Ins::Native {
            return foreign(jvm, thread, f.base, &process.memory).map(|c| NativeCall { back, ..c });
        }
        // An agent's prefix isn't in the name of the function.
        let without = jvm.without_prefix(f.method);
        let name = without.as_deref().unwrap_or(&m.name);
        let short = name.split_once('.').map_or(name, |n| n.1);
        let (method, descriptor) = short.split_at(short.find('(')?);
        let mut at = f.base as usize;
        let mut next = |wide: bool| {
            let v = thread.slots[at];
            at += 1 + wide as usize;
            v
        };
        let on = if m.flags & 0x8 == 0 { next(false) } else { 0 };
        let of = |d: &&str| Argument::Value(typed(d, next(matches!(*d, "J" | "D"))));
        Some(NativeCall {
            asked: Asked::Method,
            class: crate::drive::inspect::named(&jvm.classes[m.class as usize].name),
            method: method.into(),
            descriptor: descriptor.into(),
            on,
            arguments: types(descriptor).0.iter().map(of).collect(),
            back,
        })
    }

    /// The answer to a question for a function ([`Asked::Symbol`]): whether the library has it. `None`, of the C library: it has
    /// the one that is built in.
    pub fn native_has(&mut self, who: Who, has: Option<bool>) -> Result<(), Stop> {
        let call = self.in_native_call(who).map_err(Stop)?;
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        let (Program::Jvm(jvm), Some(Body::Jvm(thread))) =
            (&mut process.program, process.threads.get_mut(who.2).map(|t| &mut t.body))
        else {
            unreachable!("it is in a call")
        };
        match &call.asked {
            Asked::Symbol { .. } => jvm.answers_symbol(thread, &call.method, has),
            Asked::Method | Asked::Function { .. } => Err(Stop("the thread doesn't look for a function".into())),
        }
    }

    fn in_native_call(&self, who: Who) -> Result<NativeCall, String> {
        let call = self.native_call(who).ok_or("the thread is in no native method that a script plays")?;
        if !self.process(who).memory.at_rest(who.2) {
            return Err("the thread's own stores are not in memory yet".into());
        }
        Ok(call)
    }

    /// The method returns this: null of one that returns nothing.
    pub fn native_returns(&mut self, who: Who, value: Given) -> Result<(), String> {
        let call = self.in_native_call(who)?;
        self.leaves_java(who)?;
        match &call.asked {
            Asked::Method => {}
            Asked::Function { .. } => return self.function_returns(who, &call.method, value),
            Asked::Symbol { .. } => return Err("the thread looks for a function, and is in none".into()),
        }
        let gives = types(&call.descriptor).1;
        let v = match (gives, &value) {
            ("V", Given::Value(Value::Reference(0))) => None,
            ("V", _) => return Err(format!("{}.{} returns nothing", call.class, call.method)),
            _ => {
                let name = format!("the result of {}.{}", call.class, call.method);
                Some(self.fits((who.0, who.1), &name, Element::of(gives), gives, value)?)
            }
        };
        let thread = self.native_thread(who);
        if let Some(v) = v {
            thread.slots.push(v);
            if matches!(gives, "J" | "D") {
                thread.slots.push_second();
            }
        }
        thread.frames.last_mut().expect("it is in one").at += 1;
        Ok(())
    }

    /// The method throws a new exception of this class, as the class of the method knows it. Without a message it is made
    /// without arguments.
    pub fn native_throws(&mut self, who: Who, class: &str, message: Option<String>) -> Result<(), Stop> {
        let call = self.in_native_call(who).map_err(Stop)?;
        if call.asked != Asked::Method {
            return Err(Stop(format!("{} is a C function, which cannot throw a Java exception", call.method)));
        }
        self.leaves_java(who).map_err(Stop)?;
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        let (Program::Jvm(jvm), Some(Body::Jvm(thread))) =
            (&mut process.program, process.threads.get_mut(who.2).map(|t| &mut t.body))
        else {
            unreachable!("it is in a call")
        };
        jvm.throws_from_native(thread, &class.replace('.', "/"), message)
    }

    /// Writes a C function's result to where Java loads it from.
    fn function_returns(&mut self, who: Who, name: &str, value: Given) -> Result<(), String> {
        let (jvm, thread, memory) = self.jvm_thread(who).ok_or("the thread is in no call")?;
        let given = Downcall::of(jvm, thread, native_frame(jvm, thread).ok_or("it is in no call")?.0);
        let (pointer, most) = (jvm.pointer(), jvm.longs_begin_at());
        let gives = given.result(memory, pointer).ok_or("a result of an unknown type")?;
        let (size, _) = gives.size(pointer, most);
        let bytes = self.as_bytes(who, &format!("the result of {name}"), &gives, size, value)?;
        if !bytes.is_empty() {
            self.native_stores(who, given.result_at, bytes).map_err(|s| s.0)?;
        }
        self.native_thread(who).frames.last_mut().expect("it is in one").at += 1;
        Ok(())
    }

    fn byte_order(&self, who: Who) -> ByteOrder {
        self.machines[who.0 as usize].processes[who.1 as usize].memory.byte_order()
    }

    /// A value of this type as C has it in memory.
    fn as_bytes(&mut self, who: Who, what: &str, of: &Type, size: u64, value: Given) -> Result<Vec<u8>, String> {
        let order = self.byte_order(who);
        Ok(match (of, value) {
            (Type::One(Scalar::Void), Given::Value(Value::Reference(0))) => vec![],
            (Type::One(Scalar::Void), _) => return Err(format!("{what} is nothing: it is void")),
            (Type::Struct(_), Given::Bytes(b)) if b.len() as u64 == size => b,
            (Type::Struct(_), _) => return Err(format!("{what} is a struct: {size} bytes")),
            (Type::One(Scalar::Pointer), Given::Value(Value::Reference(0))) => vec![0; size as usize],
            (Type::One(Scalar::Pointer), Given::Value(Value::Whole(at))) => order.bytes(at, size as usize),
            (Type::One(Scalar::Pointer), _) => return Err(format!("{what} is an address")),
            (Type::One(s), value) => {
                let d = s.descriptor();
                let v = self.fits((who.0, who.1), what, Element::of(d), d, value)?;
                order.bytes(v, size as usize)
            }
        })
    }

    /// The native code calls Java by an address that Java gave out for that (`Linker.upcallStub`). The thread runs it from
    /// here on, and stands in the native code again once it is over ([`NativeCall::back`]).
    pub fn native_calls_stub(&mut self, who: Who, stub: u64, arguments: Vec<Given>) -> Result<(), String> {
        self.in_native_call(who)?;
        self.leaves_java(who)?;
        let (jvm, _, memory) = self.jvm_thread(who).ok_or("the thread is in no call")?;
        let (about, target) = match jvm.code_at(stub) {
            Some(Called::Java { about, target }) => (*about, *target),
            Some(Called::Freed) => return Err(format!("a call of the upcall stub at {stub}, whose arena is closed")),
            _ => return Err(format!("a call of address {stub}, where no upcall stub is")),
        };
        let (pointer, most) = (jvm.pointer(), jvm.longs_begin_at());
        let of = Signature::at(about, memory, pointer).ok_or("a type that isn't known")?;
        if of.arguments.len() != arguments.len() {
            return Err(format!("the upcall stub takes {} arguments, not {}", of.arguments.len(), arguments.len()));
        }
        // The result, the addresses of the arguments, and then these, each as a multiple of 16.
        let p = pointer as u64;
        let mut bytes = vec![0; of.result.size(pointer, most).0.next_multiple_of(16) as usize];
        let list = bytes.len();
        bytes.resize((list as u64 + p * arguments.len() as u64).next_multiple_of(16) as usize, 0);
        let mut places = Vec::new();
        for (n, (t, v)) in of.arguments.iter().zip(arguments).enumerate() {
            places.push(bytes.len() as u64);
            bytes.extend(self.as_bytes(who, &format!("argument {}", n + 1), t, t.size(pointer, most).0, v)?);
            bytes.resize(bytes.len().next_multiple_of(16), 0);
        }
        let block = self.native_allocates(who, bytes.len().max(16) as u64).map_err(|s| s.0)?;
        for (n, at) in places.iter().enumerate() {
            let at = self.byte_order(who).bytes(block + *at as i64, pointer as usize);
            bytes[list + n * pointer as usize..][..pointer as usize].copy_from_slice(&at);
        }
        if !bytes.is_empty() {
            self.native_stores(who, block as u64, bytes).map_err(|s| s.0)?;
        }
        let given = [block, 0, block + list as i64, 0, target];
        self.native_begins(who, &JavaTarget::Stub, &given, [block, stub as i64])
    }

    /// The native code calls a method of Java's, `shop.Listener.changed` or `shop.Listener.changed(I)V`, as JNI's functions do. One
    /// that isn't static has its object as the first argument; a constructor, `shop.Order.<init>`, gives a new object.
    pub fn native_calls_method(&mut self, who: Who, method: &str, mut arguments: Vec<Given>) -> Result<(), String> {
        self.in_native_call(who)?;
        self.leaves_java(who)?;
        let (class, name) = {
            let (whole, descriptor) = method.split_at(method.find('(').unwrap_or(method.len()));
            let (class, name) = whole.rsplit_once('.').ok_or_else(|| format!("no class in {method}"))?;
            (class.replace('.', "/"), format!("{name}{descriptor}"))
        };
        let (jvm, thread, _) = self.jvm_thread(who).ok_or("the thread is in no call")?;
        let by = thread.frames.last().ok_or("the thread is in no call")?.method;
        let (is_static, name) = jvm.method_like(&class, &name, by).ok_or_else(|| {
            format!(
                "{method}: the class is not loaded, or it has no such method, or several: then name one as in name(I)V"
            )
        })?;
        let takes: Vec<String> = types(&name[name.find('(').unwrap_or(0)..]).0.iter().map(|t| t.to_string()).collect();
        let is_new = name.starts_with("<init>");
        let has_object = !is_static && !is_new;
        if arguments.len() != takes.len() + has_object as usize {
            return Err(format!(
                "{class}.{name} takes {} arguments, not {}",
                takes.len() + has_object as usize,
                arguments.len()
            ));
        }
        let mut slots = Vec::new();
        if has_object {
            match arguments.remove(0) {
                Given::Value(Value::Reference(o)) if o != 0 => slots.push(o),
                Given::Value(_) | Given::Text(_) | Given::Bytes(_) => {
                    return Err(format!("{class}.{name} is called on an object: the first argument"))
                }
            }
        }
        for (n, (d, v)) in takes.iter().zip(arguments).enumerate() {
            let what = format!("argument {} of {class}.{name}", n + 1);
            slots.push(self.fits((who.0, who.1), &what, Element::of(d), d, v)?);
            if matches!(&**d, "J" | "D") {
                slots.push(0);
            }
        }
        let target = match (is_new, is_static) {
            (true, _) => JavaTarget::New { class, method: name },
            (_, true) => JavaTarget::Static { class, method: name },
            _ => JavaTarget::Virtual { class, method: name },
        };
        self.native_begins(who, &target, &slots, [0, 0])
    }

    fn native_begins(&mut self, who: Who, target: &JavaTarget, given: &[i64], words: [i64; 2]) -> Result<(), String> {
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        let (Program::Jvm(jvm), Some(Body::Jvm(thread))) =
            (&mut process.program, process.threads.get_mut(who.2).map(|t| &mut t.body))
        else {
            unreachable!("it is in a call")
        };
        jvm.calls_from_native(thread, target, given, words).map_err(|s| s.0)
    }

    /// The native code goes on after its call of Java: that one's frame goes. What it gave stays among the native method's values,
    /// so that it isn't collected before that returns.
    fn leaves_java(&mut self, who: Who) -> Result<(), String> {
        let (jvm, thread, _) = self.jvm_thread(who).ok_or("the thread is in no call")?;
        let Some((_, Some(threw))) = native_frame(jvm, thread) else { return Ok(()) };
        let frame = thread.frames.last().expect("it stands there");
        let gives = &jvm.methods[frame.method as usize].name;
        let is_reference = threw || java_result(gives).starts_with(['L', '[']);
        let kept = thread.slots.last().copied().filter(|_| is_reference);
        let [block, _] = words(jvm, thread);
        let base = frame.base as usize;
        let thread = self.native_thread(who);
        thread.frames.pop();
        thread.slots.truncate(base);
        kept.into_iter().for_each(|v| thread.slots.push(v));
        if block != 0 {
            self.native_frees(who, block as u64).map_err(|s| s.0)?;
        }
        Ok(())
    }

    /// The native method ends with this exception, one that a call of Java threw.
    pub fn native_rethrows(&mut self, who: Who, exception: i64) -> Result<(), Stop> {
        let call = self.in_native_call(who).map_err(Stop)?;
        if call.asked != Asked::Method {
            return Err(Stop(format!("{} is a C function, which cannot throw a Java exception", call.method)));
        }
        self.leaves_java(who).map_err(Stop)?;
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        let (Program::Jvm(jvm), Some(Body::Jvm(thread))) =
            (&mut process.program, process.threads.get_mut(who.2).map(|t| &mut t.body))
        else {
            unreachable!("it is in a call")
        };
        jvm.rethrows_from_native(thread, exception)
    }

    /// The C function sets `errno`, for a program that asked for it (`Linker.Option.captureCallState`). False: it didn't.
    pub fn native_sets_errno(&mut self, who: Who, errno: i32) -> Result<bool, Stop> {
        let call = self.in_native_call(who).map_err(Stop)?;
        let (jvm, thread, _) = self.jvm_thread(who).ok_or_else(|| Stop("the thread is in no call".into()))?;
        if !matches!(call.asked, Asked::Function { .. }) {
            return Err(Stop("only a C function sets errno".into()));
        }
        let (n, _) = native_frame(jvm, thread).ok_or_else(|| Stop("the thread is in no call".into()))?;
        let Some(mut at) = Downcall::of(jvm, thread, n).state_at(jvm) else { return Ok(false) };
        if jvm.system.is_windows() {
            // Behind GetLastError's and WSAGetLastError's.
            at += 8;
        }
        self.native_stores(who, at, self.byte_order(who).bytes(errno as i64, 4))?;
        Ok(true)
    }

    fn jvm_thread(&self, who: Who) -> Option<(&Jvm, &Thread, &Memory)> {
        let process = self.process_of((who.0, who.1))?;
        match (&process.program, &process.threads.get(who.2)?.body) {
            (Program::Jvm(jvm), Body::Jvm(thread)) => Some((jvm, thread, &process.memory)),
            _ => None,
        }
    }

    fn native_thread(&mut self, who: Who) -> &mut crate::jvm::Thread {
        match &mut self.machines[who.0 as usize].processes[who.1 as usize].threads.living_mut(who.2).body {
            Body::Jvm(thread) => thread,
            Body::Toy(_) | Body::Scripted(_) => unreachable!("it is in a call"),
        }
    }

    fn native_asks(&mut self, who: Who, r: Request) -> Result<Answer, Stop> {
        self.in_native_call(who).map_err(Stop)?;
        let machine = &mut self.machines[who.0 as usize];
        let answer = machine.serve(who.1, who.2, r, 0);
        machine.write_mapped_stores();
        answer
    }

    /// The library's code loads these bytes.
    pub fn native_loads(&mut self, who: Who, at: u64, count: u32) -> Result<Vec<u8>, Stop> {
        self.native_asks(who, Request::Peek(Bytes::At { from: at, count }))?.bytes()
    }

    /// The library's code stores these bytes, here or in an array.
    pub fn native_stores(&mut self, who: Who, at: u64, bytes: Vec<u8>) -> Result<(), Stop> {
        self.native_asks(who, Request::Put { at, bytes }).map(|_| ())
    }

    /// The library's code allocates a block: `malloc`.
    pub fn native_allocates(&mut self, who: Who, size: u64) -> Result<i64, Stop> {
        self.in_native_call(who).map_err(Stop)?;
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        let (Program::Jvm(jvm), Some(Body::Jvm(thread))) =
            (&mut process.program, process.threads.get(who.2).map(|t| &t.body))
        else {
            unreachable!("it is in a call")
        };
        jvm.allocates_in_native(size, Site::of(thread, who.2, false))
    }

    /// The library's code frees a block.
    pub fn native_frees(&mut self, who: Who, at: u64) -> Result<(), Stop> {
        self.in_native_call(who).map_err(Stop)?;
        let process = &self.machines[who.0 as usize].processes[who.1 as usize];
        if at != 0 && process.jvm().is_some_and(|j| j.fault_of_free(at).is_some()) {
            return self.native_asks(who, Request::BadFree(at)).map(|_| ());
        }
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        if let (Program::Jvm(jvm), Some(Body::Jvm(thread))) =
            (&mut process.program, process.threads.get(who.2).map(|t| &t.body))
        {
            if at != 0 {
                jvm.frees_in_native(at, Site::of(thread, who.2, false));
            }
        }
        Ok(())
    }
}

/// The arguments of the linker's native method that calls a C function.
struct Downcall {
    about: u64,
    /// Where the result goes, and where the addresses of the arguments are.
    result_at: u64,
    arguments_at: u64,
    /// Where `errno` goes: in this array, or 0, so many bytes from its first element.
    state: Option<(i64, u64)>,
    /// For each argument an array that its address is in, or null. JDK 22 and later have that.
    arrays: i64,
}

impl Downcall {
    /// `n`: which frame the method has.
    fn of(jvm: &Jvm, thread: &Thread, n: usize) -> Downcall {
        const ERRNO: i64 = 1 << 2;
        let f = &thread.frames[n];
        let at = |l: usize| thread.slots[f.base as usize + l];
        let has_arrays = jvm.methods[f.method as usize].name.contains("[Ljava/lang/Object;");
        let (array, offset, mask) = if has_arrays { (at(8), at(9), at(11)) } else { (0, at(8), at(10)) };
        Downcall {
            about: at(0) as u64,
            result_at: at(4) as u64,
            arguments_at: at(6) as u64,
            state: (mask & ERRNO != 0).then_some((array, offset as u64)),
            arrays: if has_arrays { at(12) } else { 0 },
        }
    }

    fn state_at(&self, jvm: &Jvm) -> Option<u64> {
        let (array, offset) = self.state?;
        Some(first(jvm, array) + offset)
    }

    fn result(&self, memory: &Memory, pointer: u8) -> Option<Type> {
        Signature::at(self.about, memory, pointer).map(|s| s.result)
    }
}

/// What a C function takes and gives.
struct Signature {
    arguments: Vec<Type>,
    result: Type,
}

impl Signature {
    /// As the linker wrote it down there.
    fn at(at: u64, memory: &Memory, pointer: u8) -> Option<Signature> {
        let list = memory.at(at + about::ARGUMENTS as u64, 8) as u64;
        let count = memory.at(at + about::COUNT as u64, 4) as u64;
        let each = (0..count).map(|n| Type::at(address(memory, list + n * pointer as u64, pointer), memory, pointer));
        let result = Type::at(memory.at(at + about::RESULT as u64, 8) as u64, memory, pointer)?;
        Some(Signature { arguments: each.collect::<Option<_>>()?, result })
    }
}

/// What a method that calls Java for native code keeps for it: a block of memory, or 0, and the stub it calls.
fn words(jvm: &Jvm, thread: &Thread) -> [i64; 2] {
    let f = thread.frames.last().expect("it stands there");
    let at = (f.base + jvm.methods[f.method as usize].arguments) as usize;
    [thread.slots[at - 2], thread.slots[at - 1]]
}

/// What the Java method gives that this one calls, by its name: see `Jvm::calls_from_native`.
fn java_result(made: &str) -> &str {
    if made.contains(".<init>(") {
        return "Ljava/lang/Object;";
    }
    let Some((_, gives)) = made.rsplit_once(')') else { return "V" };
    gives.split(' ').next().unwrap_or("V")
}

/// How the call of Java's ended on which the thread stands.
fn came_back(jvm: &Jvm, thread: &Thread, threw: bool, memory: &Memory) -> Option<Back> {
    let top = *thread.slots.last()?;
    if threw {
        return Some(Back::Threw(top));
    }
    let [block, stub] = words(jvm, thread);
    if let Some(Called::Java { about, .. }) = jvm.code_at(stub as u64) {
        let of = Signature::at(*about, memory, jvm.pointer())?.result;
        return Some(Back::Returned(match of {
            Type::One(Scalar::Void) => Argument::Value(Value::Reference(0)),
            of @ Type::One(_) | of @ Type::Struct(_) => {
                of.value(block as u64, memory, jvm.pointer(), jvm.longs_begin_at())
            }
        }));
    }
    let f = thread.frames.last()?;
    let gives = java_result(&jvm.methods[f.method as usize].name);
    Some(Back::Returned(Argument::Value(match gives {
        "V" => Value::Reference(0),
        "J" | "D" => typed(gives, thread.slots[thread.slots.len() - 2]),
        _ => typed(gives, top),
    })))
}

/// Where an array's elements begin; 0 if it is null.
fn first(jvm: &Jvm, array: i64) -> u64 {
    jvm.array_at(array).map_or(0, |a| a.0)
}

/// What the thread asks the script about C functions.
fn foreign(jvm: &Jvm, thread: &Thread, base: u32, memory: &Memory) -> Option<NativeCall> {
    let call = |asked, method: &str, descriptor, arguments| NativeCall {
        asked,
        class: String::new(),
        method: method.into(),
        descriptor,
        on: 0,
        arguments,
        back: None,
    };
    let n = thread.frames.iter().rposition(|f| f.base == base)?;
    let f = &thread.frames[n];
    if jvm.methods[f.method as usize].name.contains(".findEntry0(") {
        let (library, name) = jvm.asks_symbol(thread)?;
        return Some(call(Asked::Symbol { library }, &name, String::new(), vec![]));
    }
    let Called::Function { library, name } = jvm.code_at(function(thread, base))? else { return None };
    let given = Downcall::of(jvm, thread, n);
    let (pointer, most) = (jvm.pointer(), jvm.longs_begin_at());
    let signature = Signature::at(given.about, memory, pointer)?;
    let (mut all, mut descriptor) = (Vec::new(), String::from("("));
    for (n, of) in (0..).zip(&signature.arguments) {
        let at = address(memory, given.arguments_at + n * pointer as u64, pointer);
        descriptor += of.descriptor();
        let array = match given.arrays {
            0 => 0,
            arrays => Element::Reference.loaded(memory.at(first(jvm, arrays) + 4 * n, 4)),
        };
        all.push(match array {
            0 => of.value(at, memory, pointer, most),
            array => Argument::Value(Value::Whole((first(jvm, array) as i64) + memory.at(at, 8))),
        });
    }
    descriptor += ")";
    descriptor += signature.result.descriptor();
    Some(call(Asked::Function { library: jvm.library_name(*library).into() }, name, descriptor, all))
}
