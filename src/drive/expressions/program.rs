//! The class files of a program, as far as an expression can name them: those that are loaded, those of its JDK, and those on its
//! class path that aren't loaded yet.

use crate::disk::{Disk, Node, Place};
use crate::jvm::classfile::ClassFile;
use crate::jvm::Jvm;
use determino_base::zip::inflate::{End, Inflate};
use std::cell::OnceCell;
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;

pub(super) struct Program<'a> {
    pub jvm: &'a Jvm,
    pub disk: &'a Disk,
    /// The class whose loader is asked.
    pub class: u32,
    path: OnceCell<Path>,
}

/// What is on the class path, by the names of the classes.
#[derive(Default)]
struct Path {
    classes: BTreeMap<String, At>,
    packages: BTreeSet<String>,
}

enum At {
    File(Node),
    /// In a jar: how it is packed, and where its bytes are.
    Jar(Node, u16, std::ops::Range<usize>),
}

impl<'a> Program<'a> {
    pub fn new(jvm: &'a Jvm, disk: &'a Disk, class: u32) -> Program<'a> {
        Program { jvm, disk, class, path: OnceCell::new() }
    }

    pub fn of_the_jdk(&self, name: &str) -> Option<ClassFile> {
        ClassFile::read(self.disk.jdk.as_ref()?.file(&format!("{name}.class"))?).ok()
    }

    /// The class of this name that the class's loader has, if it is loaded.
    pub fn loaded(&self, name: &str) -> Option<&Arc<ClassFile>> {
        let c = self.jvm.class_seen(self.class, name)?;
        self.jvm.classes[c as usize].file.as_ref()
    }

    pub fn of_the_program(&self, name: &str) -> Option<Arc<ClassFile>> {
        if let Some(f) = self.loaded(name) {
            return Some(f.clone());
        }
        let bytes = match self.path().classes.get(name)? {
            At::File(n) => self.disk.bytes(&Place::Node(*n)).ok()?.to_vec(),
            At::Jar(n, method, at) => {
                let packed = self.disk.bytes(&Place::Node(*n)).ok()?.get(at.clone())?;
                if *method == 0 {
                    packed.to_vec()
                } else {
                    let mut out = vec![];
                    let (end, _) = Inflate::new(false).run(packed, &mut out, usize::MAX);
                    if !matches!(end, End::Finished) {
                        return None;
                    }
                    out
                }
            }
        };
        ClassFile::read(&bytes).ok().map(Arc::new)
    }

    pub fn file(&self, name: &str) -> Option<Arc<ClassFile>> {
        self.loaded(name).cloned().or_else(|| self.of_the_jdk(name).map(Arc::new)).or_else(|| self.of_the_program(name))
    }

    pub fn jdk_has_package(&self, name: &str) -> bool {
        let Some(jdk) = self.disk.jdk.as_ref() else { return false };
        let below = format!("{name}/");
        let has = jdk.below(&below).next().is_some();
        has
    }

    pub fn has_package(&self, name: &str) -> bool {
        let below = format!("{name}/");
        self.path().packages.contains(name) || self.jvm.classes.iter().any(|c| c.name.starts_with(&below))
    }

    /// What a class is called in source.
    pub fn named(&self, name: &str) -> String {
        match self.file(name).as_ref().map(|f| &f.outer) {
            Some(Some((Some(outer), Some(simple)))) => {
                format!("{}.{simple}", self.named(&crate::jvm::loaders::plain(outer)))
            }
            _ => name.replace('/', "."),
        }
    }

    fn path(&self) -> &Path {
        self.path.get_or_init(|| {
            let mut found = Path::default();
            let all = self.disk.all();
            let separator = if self.jvm.class_path.contains(';') { ';' } else { ':' };
            for entry in self.jvm.class_path.split(separator).filter(|e| !e.is_empty()) {
                let entry = entry.replace('\\', "/");
                let entry = entry.split_once(":/").map_or(&*entry, |_| &entry[2..]).trim_end_matches('/');
                for (path, node, _) in &all {
                    let path = path.replace('\\', "/");
                    let path = path.split_once(":/").map_or(&*path, |_| &path[2..]);
                    if path == entry {
                        let bytes = self.disk.bytes(&Place::Node(*node)).unwrap_or_default();
                        for (name, method, at) in entries(bytes).unwrap_or_default() {
                            found.adds(&name, At::Jar(*node, method, at));
                        }
                    } else if let Some(name) = path.strip_prefix(entry).and_then(|p| p.strip_prefix('/')) {
                        found.adds(name, At::File(*node));
                    }
                }
            }
            found
        })
    }
}

impl Path {
    /// The first one on the path counts.
    fn adds(&mut self, file: &str, at: At) {
        let Some(name) = file.strip_suffix(".class").filter(|n| !n.starts_with("META-INF/")) else { return };
        self.classes.entry(name.into()).or_insert(at);
        let mut package = name;
        while let Some((of, _)) = package.rsplit_once('/') {
            if !self.packages.insert(of.into()) {
                break;
            }
            package = of;
        }
    }
}

/// The files in a jar: each with its name, how it is packed (0: not at all), and where its bytes are. By the list at the jar's end.
fn entries(jar: &[u8]) -> Option<Vec<(String, u16, std::ops::Range<usize>)>> {
    let two = |at: usize| Some(u16::from_le_bytes(jar.get(at..at + 2)?.try_into().ok()?) as usize);
    let four = |at: usize| Some(u32::from_le_bytes(jar.get(at..at + 4)?.try_into().ok()?) as usize);
    let end = (0..jar.len().checked_sub(21)?).rev().take(65536).find(|at| jar[*at..].starts_with(b"PK\x05\x06"))?;
    let (count, mut at) = (two(end + 10)?, four(end + 16)?);
    let mut all = vec![];
    for _ in 0..count {
        let (method, size, header) = (two(at + 10)?, four(at + 20)?, four(at + 42)?);
        let (name, more, comment) = (two(at + 28)?, two(at + 30)?, two(at + 32)?);
        let text = String::from_utf8_lossy(jar.get(at + 46..at + 46 + name)?).into_owned();
        let from = header + 30 + two(header + 26)? + two(header + 28)?;
        all.push((text, method as u16, from..from + size));
        at += 46 + name + more + comment;
    }
    Some(all)
}
