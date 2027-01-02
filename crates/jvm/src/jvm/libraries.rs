//! Libraries with native methods and C functions that a script plays: see `src/drive/native_calls.rs`.

use crate::jvm::instructions::Ins;
use crate::jvm::link::{call, INTERFACE, NATIVE, SPECIAL, STATIC, STATICALLY, VIRTUAL};
use crate::jvm::native::foreign::{is_c_library, is_here, Foreign, POSIX};
use crate::jvm::native_memory::Site;
use crate::jvm::{Element, Handler, Jvm, Kind, Ref, Stop, Thread, Trouble};
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Libraries {
    /// As `System.loadLibrary` names them, or patterns of a file's name with `*` in them.
    pub names: Vec<String>,
    /// The program loaded one. From there on the script has its native methods.
    pub is_loaded: bool,
    /// The files that the program tried to load by their paths and that nobody supplies.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub absent: Vec<String>,
    /// What C code can be called: the first at [`Jvm::functions_begin`], each of [`APART`] bytes.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    called: Vec<Called>,
    /// Which of them are freed stubs, the one freed first at the front.
    #[serde(default, skip_serializing_if = "VecDeque::is_empty")]
    freed: VecDeque<u32>,
}

/// What is at an address that can be called.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Called {
    /// A function of this library, by its handle.
    Function { library: i64, name: String },
    /// For C to call Java: what the linker wrote about it, and the method handle.
    Java { about: u64, target: i64 },
    /// One of those, freed.
    Freed,
}

/// The handle of the C library. Others have 1 and the place of their name in the list; 0 is none.
pub(crate) const C_LIBRARY: i64 = 1 << 20;

const APART: u64 = 16;
/// There is room for so many functions.
const FUNCTIONS: u64 = 1 << 16;

/// So many freed upcall stubs keep their addresses to themselves, so that a call of one says that its arena is closed.
/// The address of one freed before those goes to the next new stub, as a real JVM's code cache gives it out again: a
/// program that makes and frees stubs for as long as it runs needs no more of them.
pub const RESTING_STUBS: usize = 1024;

impl Libraries {
    pub fn is_empty(&self) -> bool {
        self.names.is_empty() && self.called.is_empty()
    }
}

/// Whether a text is as a pattern says, where `*` stands for anything.
fn is_like(text: &str, pattern: &str) -> bool {
    let Some((first, rest)) = pattern.split_once('*') else { return text == pattern };
    let Some(left) = text.strip_prefix(first) else { return false };
    left.char_indices().map(|c| c.0).chain([left.len()]).any(|i| is_like(&left[i..], rest))
}

impl Jvm {
    /// From now on a script plays the native methods of a library of this name.
    pub fn plays_library(&mut self, name: &str) {
        if !self.libraries.names.iter().any(|n| n == name) {
            self.libraries.names.push(name.into());
        }
        // Whoever called one before was told that no library has it.
        for id in 0..self.methods.len() {
            let m = &self.methods[id];
            if m.flags & NATIVE != 0 && m.member.is_some() && !m.code.is_empty() && !self.is_jdks(m.class) {
                self.methods[id].code.clear();
            }
        }
    }

    /// A new array for so many bytes: it, and where the first is. None: the class isn't there yet.
    pub fn new_bytes(&mut self, count: u32) -> Option<(i64, u64)> {
        let class = self.known("[B").ok()?;
        let array = self.make_array(class, count);
        Some((array, self.bytes_of(array)))
    }

    /// A new array of this class with so many elements. None: the class isn't an array's, or the heap has no room.
    pub fn new_array(&mut self, class: u32, count: u32) -> Option<i64> {
        self.classes.get(class as usize)?.element.as_ref()?;
        self.room_for_array(class, count as i64).ok()?;
        Some(self.make_array(class, count))
    }

    /// Where the first element of this array is, how many bytes each has, and how many there are.
    pub fn array_at(&self, reference: i64) -> Option<(u64, u8, u32)> {
        let object = self.objects.get(self.object_number(reference)?.index())?;
        let Kind::Array(count) = object.kind else { return None };
        let of = self.classes[object.class as usize].name.strip_prefix('[')?.to_string();
        let each = Element::of(&of);
        Some((reference as u64 + self.first(each), each.size(), count))
    }

    /// The code of a library allocates a block.
    pub fn allocates_in_native(&mut self, size: u64, by: Site) -> Result<i64, Stop> {
        match self.addresses_outside(size) {
            Err(Trouble::Stop(s)) => Err(s),
            _ => Ok(self.allocates_native(size, by)),
        }
    }

    /// It frees one, which is no error.
    pub fn frees_in_native(&mut self, at: u64, by: Site) {
        self.frees_native(at, by);
    }

    /// The native method that this thread is in throws a new exception.
    pub fn throws_from_native(
        &mut self,
        thread: &mut Thread,
        class: &str,
        message: Option<String>,
    ) -> Result<(), Stop> {
        let method = thread.frames.last().expect("it is in one").method;
        let throw = self.thrower_for(method, class, message);
        match thread.call(self, throw) {
            Err(Trouble::Stop(s)) => Err(s),
            _ => Ok(()),
        }
    }

    /// The same with an exception that is there.
    pub fn rethrows_from_native(&mut self, thread: &mut Thread, exception: i64) -> Result<(), Stop> {
        const NAME: &str = "native code's throw";
        let made = self.method_names.get(NAME).copied();
        let made = made.unwrap_or_else(|| self.made(NAME, 1, 1, vec![Ins::Local(0), Ins::Throw]));
        thread.slots.push(exception);
        match thread.call(self, made) {
            Err(Trouble::Stop(s)) => Err(s),
            _ => Ok(()),
        }
    }

    /// The program loads a library from a file of this name.
    pub(crate) fn loads_library(&mut self, file: &str) -> bool {
        let is = self.library_of(file).is_some();
        self.libraries.is_loaded |= is;
        is
    }

    /// Which of the script's a file is.
    fn library_of(&self, file: &str) -> Option<usize> {
        let (begins, ends) = (self.system.library_begins(), self.system.library_ends());
        let short = file.strip_prefix(begins).and_then(|f| f.strip_suffix(ends)).unwrap_or(file);
        self.libraries.names.iter().position(|n| is_like(short, n) || is_like(file, n))
    }

    /// The program opens a library to look for functions in it: its handle, or 0.
    pub(crate) fn opens_library(&mut self, path: &str) -> i64 {
        let file = path.rsplit(['/', '\\']).next().unwrap_or(path);
        match self.library_of(file) {
            Some(n) => n as i64 + 1,
            None if is_c_library(file) => C_LIBRARY,
            None => {
                // The JDK's own go by their names alone, and it does without them.
                if file != path && !self.libraries.absent.iter().any(|l| l == path) {
                    self.libraries.absent.push(path.to_string());
                }
                0
            }
        }
    }

    /// The script's library that is asked first for a function of the C library's: that of the name `c`.
    pub(crate) fn adds_to_c(&self) -> Option<i64> {
        self.libraries.names.iter().position(|n| n == "c").map(|n| n as i64 + 1)
    }

    /// As the script named the library of this handle.
    pub fn library_name(&self, handle: i64) -> &str {
        match handle {
            C_LIBRARY => "c",
            n => self.libraries.names.get(n as usize - 1).map_or("", |n| n),
        }
    }

    /// The addresses of functions begin there: in no block, and in no mapped file.
    fn functions_begin(&self) -> u64 {
        self.width.files() - APART * FUNCTIONS
    }

    /// What is at this address.
    pub fn code_at(&self, at: u64) -> Option<&Called> {
        let n = at.checked_sub(self.functions_begin()).filter(|n| n.is_multiple_of(APART))?;
        self.libraries.called.get((n / APART) as usize)
    }

    pub(crate) fn new_called(&mut self, what: Called) -> Result<i64, Stop> {
        let all = &mut self.libraries.called;
        // The same function is always at the same address.
        let n = match all.iter().position(|c| *c == what && matches!(c, Called::Function { .. })) {
            Some(n) => n,
            None if matches!(what, Called::Java { .. }) && self.libraries.freed.len() > RESTING_STUBS => {
                let n = self.libraries.freed.pop_front().expect("there are some") as usize;
                all[n] = what;
                n
            }
            None => {
                all.push(what);
                all.len() - 1
            }
        };
        if n as u64 >= FUNCTIONS {
            return Err(Stop(format!("more than {FUNCTIONS} C functions and upcall stubs")));
        }
        Ok((self.functions_begin() + APART * n as u64) as i64)
    }

    pub(crate) fn frees_stub(&mut self, at: u64) {
        let n = (at - self.functions_begin()) / APART;
        if let Some(c) = self.libraries.called.get_mut(n as usize).filter(|c| matches!(c, Called::Java { .. })) {
            *c = Called::Freed;
            self.libraries.freed.push_back(n as u32);
        }
    }

    /// Method handles that C code can call.
    pub(crate) fn stub_targets(&self) -> impl Iterator<Item = i64> + '_ {
        self.libraries.called.iter().filter_map(|c| match c {
            Called::Java { target, .. } => Some(*target),
            _ => None,
        })
    }

    /// The address of a function of the C library that is built in.
    pub fn finds_in_c(&mut self, name: &str) -> Result<i64, Stop> {
        if self.system.is_windows() && POSIX.contains(&name) {
            return Ok(0);
        }
        if !is_here(name) {
            return Err(Stop(format!("the C function {name}: a NativeLibrary with the name \"c\" can have it")));
        }
        self.new_called(Called::Function { library: C_LIBRARY, name: name.into() })
    }

    /// The name of the function that the thread looks for, and the library.
    pub fn asks_symbol(&self, thread: &Thread) -> Option<(String, String)> {
        let name = self.literal(thread.top(0)).ok()?.to_string();
        Some((self.library_name(thread.top(1)).into(), name))
    }

    /// The script says whether it has it. If it has nothing to say of one of the C library's, that is the one built in.
    pub fn answers_symbol(&mut self, thread: &mut Thread, name: &str, has: Option<bool>) -> Result<(), Stop> {
        let library = thread.top(1);
        // One of the C library's that is the script's belongs to the library that has them.
        let of = if library == C_LIBRARY { self.adds_to_c().unwrap_or(library) } else { library };
        let at = match has {
            Some(true) => self.new_called(Called::Function { library: of, name: name.into() })?,
            None if library == C_LIBRARY => self.finds_in_c(name)?,
            _ => 0,
        };
        thread.drop(2);
        thread.slots.push(at);
        thread.frames.last_mut().expect("it is in the method").at += 1;
        Ok(())
    }

    /// Whether the thread is in a native method or C function that the script does, or asks where one is.
    pub fn is_played(&self, i: Ins, thread: &Thread) -> bool {
        match i {
            Ins::Native => self.libraries.is_loaded,
            Ins::Foreign(f) => f.is_played(self, thread),
            _ => false,
        }
    }
}

/// What native code calls.
#[derive(Clone, PartialEq, Debug)]
pub enum JavaTarget {
    /// The method that the linker has for calls from C.
    Stub,
    /// This one of a class, as `name(I)V`, for the object that is the first argument.
    Virtual {
        class: String,
        method: String,
    },
    Static {
        class: String,
        method: String,
    },
    /// This constructor, for a new object, which is what it gives.
    New {
        class: String,
        method: String,
    },
}

impl Jvm {
    /// The method of a class or of what it extends with this name, `run` or `run(I)V`: the class that has it, whether it
    /// is static, and its name with the descriptor. None: the class isn't there yet, or has no such method, or several.
    pub fn method_like(&self, class: &str, method: &str, by: u32) -> Option<(bool, String)> {
        let loader = self.loader_of(self.methods[by as usize].class);
        let c = *self.class_names.get(crate::jvm::loaders::seen_by(loader, class).as_str())?;
        let fits = |m: &&crate::jvm::classfile::Member| match method.contains('(') {
            true => method.strip_prefix(&*m.name) == Some(&m.descriptor),
            false => *m.name == *method,
        };
        let mut found = Vec::new();
        // A constructor isn't inherited.
        let own = [c];
        let all = if method.starts_with("<init>") { &own[..] } else { &self.classes[c as usize].all };
        for c in all {
            let Some(file) = &self.classes[*c as usize].file else { continue };
            for m in file.methods.iter().filter(fits) {
                let named = (m.flags & STATIC != 0, format!("{}{}", m.name, m.descriptor));
                if !found.contains(&named) {
                    found.push(named);
                }
            }
        }
        <[_; 1]>::try_from(found).ok().map(|[m]| m)
    }

    /// The native code that the thread is in calls Java. It stands at [`Foreign::CameBack`] when that is over. The words are kept
    /// in the frame behind the arguments, for whoever takes the result.
    pub fn calls_from_native(
        &mut self,
        thread: &mut Thread,
        target: &JavaTarget,
        arguments: &[i64],
        words: [i64; 2],
    ) -> Result<(), Stop> {
        let by = thread.frames.last().expect("it is in a native method").method;
        let class = self.methods[by as usize].class;
        let what = match target {
            JavaTarget::Stub => "an upcall stub".into(),
            JavaTarget::Virtual { class, method }
            | JavaTarget::Static { class, method }
            | JavaTarget::New { class, method } => format!("{class}.{method}"),
        };
        // Whatever loads the class of the native method finds the class.
        let name = format!("native code's call of {what} by {class}");
        let made = match self.method_names.get(name.as_str()) {
            Some(m) => *m,
            None => {
                let all = (0..arguments.len() as u16).map(Ins::Local);
                let mut code = Vec::new();
                let slashed = |c: &str| c.replace('.', "/");
                match target {
                    JavaTarget::Stub => {
                        let (class, up) = (
                            "jdk/internal/foreign/abi/fallback/LibFallback",
                            "doUpcall(JJLjava/lang/invoke/MethodHandle;)V",
                        );
                        code.extend(all);
                        code.push(self.refer(call(STATICALLY, class, up)));
                    }
                    JavaTarget::Static { class, method } => {
                        code.extend(all);
                        code.push(self.refer(call(STATICALLY, &slashed(class), method)));
                    }
                    JavaTarget::Virtual { class: of, method } => {
                        let of = slashed(of);
                        let seen = crate::jvm::loaders::seen_by(self.loader_of(class), &of);
                        let c = self.class_names.get(seen.as_str()).map(|c| self.classes[*c as usize].flags);
                        let is_interface = c.is_some_and(|f| f & crate::jvm::link::IS_INTERFACE != 0);
                        code.extend(all);
                        code.push(self.refer(call(if is_interface { INTERFACE } else { VIRTUAL }, &of, method)));
                    }
                    JavaTarget::New { class, method } => {
                        code.extend([self.refer(Ref::New(slashed(class))), Ins::Dup(1, 0)]);
                        code.extend(all);
                        code.push(self.refer(call(SPECIAL, &slashed(class), method)));
                    }
                }
                let to = code.len() as u32;
                code.extend([false, true].map(|threw| Ins::Foreign(Foreign::CameBack { threw })));
                let n = arguments.len() as u32 + 2;
                let made = self.made(&name, n, n, code);
                let m = &mut self.methods[made as usize];
                m.class = class;
                m.handlers.push(Handler { from: 0, to, at: to + 1, class: None });
                made
            }
        };
        arguments.iter().chain(&words).for_each(|v| thread.slots.push(*v));
        match thread.call(self, made) {
            Err(Trouble::Stop(s)) => Err(s),
            Err(_) => Err(Stop("native code that calls Java at the end of the thread's stack".into())),
            Ok(()) => Ok(()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::is_like;

    #[test]
    fn a_star_in_a_librarys_name_stands_for_anything() {
        assert!(is_like("store", "store") && is_like("store123", "store*") && is_like("a-store-x64", "*store*64"));
        assert!(!is_like("stores", "store") && !is_like("sto", "store*") && !is_like("a-store-x86", "*store*64"));
    }
}
