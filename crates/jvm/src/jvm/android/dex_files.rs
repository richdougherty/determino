//! Android's: the DEX files that a program's loaders have open. Nothing looks into them but the runtime.

use crate::guest::{Request, Stop};
use crate::jvm::android::Next;
use crate::jvm::classfile::ClassFile;
use crate::jvm::loaders::MOST_DIMENSIONS;
use crate::jvm::native::art::tools::{is_context, Filter};
use crate::jvm::slots::Slots;
use crate::jvm::{Jvm, Trouble};
use determino_base::android::unpacked;
use determino_dex::Dex;
use serde::{Deserialize, Serialize};
use std::sync::Arc;

/// What stands for the bytes of a class in one of them: this, the number of the file, and that of the class.
const PLACE: &[u8; 8] = b"of a dex";

/// One of them. A world is written with its bytes.
#[derive(Clone, Serialize, Deserialize)]
#[serde(try_from = "Kept", into = "Kept")]
pub(crate) struct Opened {
    /// The loader that it was opened for.
    pub(crate) loader: i64,
    pub(crate) dex: Arc<Dex>,
    bytes: Arc<Vec<u8>>,
}

#[derive(Serialize, Deserialize)]
struct Kept {
    loader: i64,
    place: String,
    bytes: Arc<Vec<u8>>,
}

impl TryFrom<Kept> for Opened {
    type Error = String;
    fn try_from(k: Kept) -> Result<Opened, String> {
        let dex = Arc::new(Dex::read(&k.bytes).map_err(|e| e.0)?.from_file(k.place));
        Ok(Opened { loader: k.loader, dex, bytes: k.bytes })
    }
}

impl From<Opened> for Kept {
    fn from(o: Opened) -> Kept {
        Kept { loader: o.loader, place: o.dex.place.clone(), bytes: o.bytes }
    }
}

impl PartialEq for Opened {
    fn eq(&self, o: &Opened) -> bool {
        (self.loader, &self.dex.place, &self.bytes) == (o.loader, &o.dex.place, &o.bytes)
    }
}
impl Eq for Opened {}

impl std::fmt::Debug for Opened {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        write!(f, "a DEX file of {} classes for {}", self.dex.classes.len(), self.loader)
    }
}

/// What each needs on the stack, the last on top.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum DexFiles {
    /// The file's name or null, an array of bytes with all of a jar or a DEX file, the loader: the number of the first DEX file in it, and how many
    /// there are; or -1 if it isn't one, and -2 if the jar has none.
    Open,
    /// The name of a class, the number of a file: the class's number in it, or -1.
    Find,
    /// The number of a file: how many classes it has.
    Count,
    /// The number of a file, that of a class: the class's name.
    NameAt,
    /// The loader of the program's classes: nothing.
    IsPrograms,
    /// Nothing: that loader.
    Programs,
    /// A text: may it be a class's name?
    IsName,
    /// A text: can ART read it for the loaders of a program?
    IsContext,
    /// The name of a way to compile: 1 or 0, or a text or null.
    Filter(Filter),
    /// The number of a file: how many bytes it has.
    Size,
    /// The name of a class: that of what it holds, if it is an array's.
    Holds,
}

impl DexFiles {
    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        Ok(match self {
            DexFiles::Open => Request::Peek(jvm.whole(slots[slots.len() - 2])?),
            _ => Request::Own,
        })
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, input: Vec<u8>) -> Result<Next, Trouble> {
        let mut pop = || slots.pop().expect("its operands");
        let text = match self {
            DexFiles::Open => {
                let (loader, _, name) = (pop(), pop(), pop());
                let name = if name == 0 { "Anonymous-DexFile".into() } else { jvm.literal(name)?.to_string() };
                let first = jvm.opened.len() as i64;
                let found = match jvm.opens(&name, input, loader) {
                    Some(0) => [-2, 0],
                    Some(n) => [first, n as i64],
                    None => [-1, 0],
                };
                slots.extend(found);
                return Ok(Next::Nothing);
            }
            DexFiles::Find => {
                let (file, name) = (pop() as usize, pop());
                let of = format!("L{};", jvm.literal(name)?.replace('.', "/"));
                let found = jvm.opened.get(file).and_then(|o| class_in(&o.dex, &of));
                slots.push(found.map_or(-1, |n| n as i64));
                return Ok(Next::Nothing);
            }
            DexFiles::Count => {
                let file = pop() as usize;
                slots.push(jvm.opened.get(file).map_or(0, |o| o.dex.classes.len() as i64));
                return Ok(Next::Nothing);
            }
            DexFiles::IsPrograms => {
                jvm.programs_loader = pop();
                return Ok(Next::Nothing);
            }
            DexFiles::Programs => {
                slots.push(jvm.programs_loader);
                return Ok(Next::Nothing);
            }
            DexFiles::IsName => {
                let name = pop();
                slots.push(is_name(jvm.literal(name)?) as i64);
                return Ok(Next::Nothing);
            }
            DexFiles::IsContext => {
                let text = pop();
                slots.push(is_context(jvm.literal(text)?) as i64);
                return Ok(Next::Nothing);
            }
            DexFiles::Filter(f) => {
                let name = pop();
                match f.of(jvm.literal(name)?) {
                    Ok(yes) => slots.push(yes as i64),
                    Err(None) => slots.push(0),
                    Err(Some(to)) => {
                        let (at, bytes) = jvm.android_text_of(to)?;
                        slots.push(at);
                        return Ok(Next::Fill(at, bytes));
                    }
                }
                return Ok(Next::Nothing);
            }
            DexFiles::Size => {
                let file = pop() as usize;
                slots.push(jvm.opened.get(file).map_or(0, |o| o.bytes.len() as i64));
                return Ok(Next::Nothing);
            }
            DexFiles::NameAt => {
                let (class, file) = (pop() as usize, pop() as usize);
                let dex = &jvm.opened[file].dex;
                dex.descriptor(dex.classes[class].ty).map_err(|e| Stop(e.0))?
            }
            DexFiles::Holds => {
                let name = pop();
                jvm.literal(name)?.to_string()
            }
        };
        let of = text.trim_start_matches('[');
        let is_plain = self == DexFiles::Holds && of.len() == text.len();
        let of = if is_plain { of } else { of.trim_start_matches('L').trim_end_matches(';') };
        let (at, bytes) = jvm.android_text_of(&of.replace('/', "."))?;
        slots.push(at);
        Ok(Next::Fill(at, bytes))
    }
}

/// Whether the runtime looks for a class by this name at all: one of parts with points between, or an array's.
fn is_name(name: &str) -> bool {
    let of = name.trim_start_matches('[');
    if name.len() - of.len() > MOST_DIMENSIONS {
        return false;
    }
    let parts = match of.len() < name.len() {
        true if of.len() == 1 => return "BCDFIJSZ".contains(of),
        true => match of.strip_prefix('L').and_then(|of| of.strip_suffix(';')) {
            Some(parts) => parts,
            None => return false,
        },
        false => of,
    };
    let may = |c: char| c.is_ascii_alphanumeric() || "$-_ ".contains(c) || !c.is_ascii();
    parts.split('.').all(|p| !p.is_empty() && p.chars().all(may))
}

fn class_in(dex: &Dex, descriptor: &str) -> Option<usize> {
    dex.classes.iter().position(|c| dex.descriptor(c.ty).is_ok_and(|d| d == descriptor))
}

impl Jvm {
    /// How many DEX files are in it, if it is a file of theirs at all. A jar's have to be called `classes.dex`, `classes2.dex` and so on.
    fn opens(&mut self, name: &str, bytes: Vec<u8>, loader: i64) -> Option<usize> {
        let all = if bytes.starts_with(b"dex\n") {
            vec![bytes]
        } else {
            let mut files = unpacked(&bytes)?;
            let name = |n: usize| if n == 1 { "classes.dex".into() } else { format!("classes{n}.dex") };
            let next = |n| files.iter_mut().find(|f| f.0 == name(n)).map(|f| std::mem::take(&mut f.1));
            (1..).map_while(next).collect()
        };
        let place = |n: usize| if n == 1 { name.to_string() } else { format!("{name}!classes{n}.dex") };
        let read = |(n, bytes): (usize, Vec<u8>)| {
            Some((Arc::new(Dex::read(&bytes).ok()?.from_file(place(n))), Arc::new(bytes)))
        };
        let all: Vec<_> = (1..).zip(all).map(read).collect::<Option<_>>()?;
        let count = all.len();
        self.opened.extend(all.into_iter().map(|(dex, bytes)| Opened { loader, dex, bytes }));
        Some(count)
    }

    /// A class of the library, or of the program's own class path: the runtime finds it there without a loader's Java code.
    pub(crate) fn in_mapped_dex(&self, name: &str) -> Option<Result<ClassFile, Stop>> {
        if let Some(library) = &self.library {
            let found = library.file(&format!("{name}.class")).and_then(|place| library.in_dex(place));
            if let Some((dex, class)) = found {
                return Some(ClassFile::of_dex(dex, class));
            }
        }
        let of = format!("L{name};");
        let own = self.opened.iter().filter(|o| o.loader == self.programs_loader);
        own.filter_map(|o| Some((o, class_in(&o.dex, &of)?))).next().map(|(o, n)| {
            let mut file = ClassFile::of_dex(&o.dex, &o.dex.classes[n])?;
            file.not_the_jdks(self.choices.contended_in_programs);
            Ok(file)
        })
    }

    /// What stands for the bytes of a class: for a definition that has no array of them.
    pub(crate) fn place_in_dex(file: i64, class: i64) -> Vec<u8> {
        [&PLACE[..], &(file as u32).to_be_bytes(), &(class as u32).to_be_bytes()].concat()
    }

    pub(crate) fn at_place_in_dex(&self, bytes: &[u8]) -> Option<Result<ClassFile, Stop>> {
        let place = bytes.strip_prefix(PLACE)?;
        let number = |at: usize| Some(u32::from_be_bytes(place.get(at..at + 4)?.try_into().ok()?) as usize);
        let dex = &self.opened.get(number(0)?)?.dex;
        Some(ClassFile::of_dex(dex, dex.classes.get(number(4)?)?))
    }
}
