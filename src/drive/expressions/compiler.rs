//! The compiler for expressions: the Eclipse one for Java, which runs in an emulated machine of its own. So an expression means
//! the same wherever determino runs, also in a browser, and no JDK's `javac` is needed there.

use super::compiled::Compiled;
use crate::drive::setup::{java_machine_of, Settings};
use crate::drive::{Ended, Run};
use crate::jvm::classfile::ClassFile;
use crate::jvm::image::Image;
use crate::memory::Memory;
use crate::world::World;
use std::collections::{BTreeMap, HashMap};
use std::sync::Arc;

/// Ours, that goes between the compiler and whoever asks it: see `ExpressionCompiler.java`.
const OURS: [(&str, &[u8]); 4] = [
    ("ExpressionCompiler.class", include_bytes!("classes/ExpressionCompiler.class")),
    ("ExpressionCompiler$Known.class", include_bytes!("classes/ExpressionCompiler$Known.class")),
    ("ExpressionCompiler$Messages.class", include_bytes!("classes/ExpressionCompiler$Messages.class")),
    ("ExpressionCompiler$Unit.class", include_bytes!("classes/ExpressionCompiler$Unit.class")),
];

/// So many jobs one machine does. It keeps what it knows of classes, and its heap grows.
const JOBS: u32 = 400;
/// Programs whose classes it remembers.
const VIEWS: usize = 8;
/// A job that takes more steps than this has gone wrong.
const MOST: u64 = 4_000_000_000;

/// Compiles the expressions of [`World::evaluate`], and keeps what it compiled: an expression in the same place, with variables
/// of the same types, is compiled once, for all copies of a world.
pub(super) struct ExpressionCompiler {
    jar: Arc<Vec<u8>>,
    /// One for each JDK.
    machines: Vec<Emulated>,
    views: Vec<(Arc<ClassFile>, u64)>,
    next_view: u64,
    /// By the view and the source.
    pub(super) known: HashMap<(u64, String), Result<Arc<Compiled>, String>>,
}

struct Emulated {
    jdk: Image,
    /// As it was before its first job.
    fresh: World,
    now: World,
    jobs: u32,
}

/// What the compiler asks for.
pub(super) enum Wants<'a> {
    Class(&'a str),
    Package(&'a str),
}

/// For how long an answer holds.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum Holds {
    /// For all programs on this JDK.
    Always,
    /// For this program.
    Program,
    /// For this job.
    Once,
}

/// An answer: a class file, or whether there is such a package.
pub(super) enum Found {
    Nothing,
    Class(Vec<u8>),
    Package,
}

pub(super) struct Job<'a> {
    pub jdk: &'a Image,
    /// What classes are let use of each other, which their stubs depend on.
    pub kind: &'a str,
    pub view: u64,
    /// Java's.
    pub version: u16,
    pub name: &'a str,
    /// The outermost class around the expression, and others with commas between: answers for them and those within them hold
    /// for the job.
    pub around: &'a str,
    pub source: &'a str,
}

/// The class files, by the names of the classes, or the compiler's messages.
pub(super) type Made = Result<BTreeMap<String, Vec<u8>>, Vec<String>>;

impl ExpressionCompiler {
    /// With the Eclipse compiler for Java, a jar that whoever calls this has: `org.eclipse.jdt:ecj`, 3.37 or later.
    pub fn new(jar: Vec<u8>) -> ExpressionCompiler {
        let jar = without_signatures(jar);
        ExpressionCompiler { jar: Arc::new(jar), machines: vec![], views: vec![], next_view: 0, known: HashMap::new() }
    }

    /// The number of the program that has this class. All copies of a world share it.
    pub(super) fn view_of(&mut self, class: &Arc<ClassFile>) -> u64 {
        if let Some(i) = self.views.iter().position(|v| Arc::ptr_eq(&v.0, class)) {
            let found = self.views.remove(i);
            let n = found.1;
            self.views.push(found);
            return n;
        }
        if self.views.len() == VIEWS {
            let (_, old) = self.views.remove(0);
            self.known.retain(|k, _| k.0 != old);
            for m in &mut self.machines {
                // For each kind; one that it never had is no matter.
                for kind in super::KINDS {
                    m.now.type_text(0, &format!("forget {kind} {old}\n"));
                }
            }
        }
        self.next_view += 1;
        self.views.push((class.clone(), self.next_view));
        self.next_view
    }

    pub(super) fn compile(&mut self, job: &Job, find: &mut dyn FnMut(Wants) -> (Holds, Found)) -> Result<Made, String> {
        let i = match self.machines.iter().position(|m| m.jdk == *job.jdk) {
            Some(i) => i,
            None => {
                self.machines.push(Emulated::new(job.jdk.clone(), &self.jar)?);
                self.machines.len() - 1
            }
        };
        let m = &mut self.machines[i];
        if m.jobs == JOBS {
            (m.now, m.jobs) = (m.fresh.clone(), 0);
        }
        m.jobs += 1;
        let done = m.does(job, find);
        if done.is_err() {
            (m.now, m.jobs) = (m.fresh.clone(), 0);
        }
        done
    }
}

impl Emulated {
    fn new(jdk: Image, jar: &[u8]) -> Result<Emulated, String> {
        let mut files: BTreeMap<String, Vec<u8>> = OURS.map(|(n, b)| (n.to_string(), b.to_vec())).into();
        files.insert("ecj.jar".into(), jar.to_vec());
        let mut m = java_machine_of(jdk.clone(), "compiler", Memory::x86(), &files, "ecj.jar,.", "ExpressionCompiler")?;
        // The compiler is as it was published, and its checks would take longer than an expression.
        let options = vec!["-XX:-BytecodeVerificationRemote".into()];
        Settings { options, heap: 1 << 30, ..Settings::default() }.apply(&mut m)?;
        let mut w = World::default();
        w.add(m);
        // Nobody looks at how it copies arrays: that is one step each.
        w.step("intrinsic 0/0/all/whole".parse()?).map_err(|e| e.0)?;
        let mut all = Emulated { jdk, fresh: w.clone(), now: w, jobs: 0 };
        all.goes_on()?;
        all.fresh = all.now.clone();
        Ok(all)
    }

    /// Until it waits for a line. What it wrote.
    fn goes_on(&mut self) -> Result<String, String> {
        let (ended, _) = self.now.run(&Run { most: MOST, time: 0, ..Run::default() }).map_err(|e| e.0)?;
        let said = String::from_utf8_lossy(&std::mem::take(&mut self.now.machines[0].console)).into_owned();
        if ended == Ended::Rests && self.now.machines[0].processes[0].ended.is_none() {
            return Ok(said);
        }
        Err(format!("the compiler for expressions ended or did not end a job: {}", said.trim_end()))
    }

    fn does(&mut self, job: &Job, find: &mut dyn FnMut(Wants) -> (Holds, Found)) -> Result<Made, String> {
        let Job { kind, view, version, name, around, .. } = job;
        let text = base64(job.source.as_bytes());
        self.now.type_text(0, &format!("compile {kind} {view} {version} {name} {around} {text}\n"));
        let (mut files, mut errors) = (BTreeMap::new(), vec![]);
        loop {
            let said = self.goes_on()?;
            let mut answer = None;
            for line in said.lines() {
                let wrong = || format!("the compiler for expressions failed: {}", said.trim_end());
                match line.split(' ').collect::<Vec<_>>()[..] {
                    ["done"] => return Ok(if errors.is_empty() { Ok(files) } else { Err(errors) }),
                    ["error", text] => {
                        let text = from_base64(text).ok_or_else(wrong)?;
                        errors.push(String::from_utf8_lossy(&text).into());
                    }
                    ["file", name, bytes] => {
                        files.insert(name.into(), from_base64(bytes).ok_or_else(wrong)?);
                    }
                    ["class", name] => answer = Some(find(Wants::Class(name))),
                    ["package", name] => answer = Some(find(Wants::Package(name))),
                    _ => return Err(wrong()),
                }
            }
            let (holds, found) = answer.ok_or("the compiler for expressions waits for nothing")?;
            let holds = match holds {
                Holds::Always => '*',
                Holds::Program => '=',
                Holds::Once => '!',
            };
            let found = match found {
                Found::Nothing => "-".into(),
                Found::Package => "+".into(),
                Found::Class(bytes) => base64(&bytes),
            };
            self.now.type_text(0, &format!("{holds} {found}\n"));
        }
    }
}

const DIGITS: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

fn base64(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for three in bytes.chunks(3) {
        let n = (0..3).fold(0, |n, i| n << 8 | *three.get(i).unwrap_or(&0) as usize);
        for i in 0..4 {
            out.push(if i <= three.len() { DIGITS[n >> (18 - 6 * i) & 63] as char } else { '=' });
        }
    }
    out
}

fn from_base64(text: &str) -> Option<Vec<u8>> {
    let mut out = vec![];
    for four in text.trim_end_matches('=').as_bytes().chunks(4) {
        let mut n = 0;
        for i in 0..4 {
            let digit = four.get(i).map_or(Some(0), |c| DIGITS.iter().position(|d| d == c))?;
            n = n << 6 | digit;
        }
        out.extend([n >> 16, n >> 8, n].map(|b| b as u8).iter().take(four.len() * 3 / 4));
    }
    Some(out)
}

/// The jar with other names for the files that hold its signatures. The JDK would check each class by them, which takes half of the compiler's start.
fn without_signatures(mut jar: Vec<u8>) -> Vec<u8> {
    const AT: &[u8] = b"META-INF/";
    let found = jar.windows(AT.len()).enumerate().filter(|(_, w)| *w == AT).map(|(i, _)| i);
    let is_one = |&at: &usize| {
        let name = &jar[at + AT.len()..];
        let stem = name.iter().take_while(|c| c.is_ascii_uppercase() || c.is_ascii_digit() || **c == b'_').count();
        stem > 0 && [&b".MF"[..], b".SF", b".RSA", b".DSA", b".EC"].iter().any(|e| name[stem..].starts_with(e))
    };
    for at in found.filter(is_one).collect::<Vec<_>>() {
        jar[at] = b'X';
    }
    jar
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_there_and_back() {
        for text in ["", "a", "ab", "abc", "abcd"] {
            assert_eq!(from_base64(&base64(text.as_bytes())).unwrap(), text.as_bytes());
        }
        assert_eq!(base64(b"ab"), "YWI=");
        assert_eq!(from_base64("?"), None);
    }

    #[test]
    fn a_jars_signatures_have_other_names() {
        let jar = b"META-INF/MANIFEST.MF META-INF/ECLIPSE_.SF META-INF/ECLIPSE_.RSA META-INF/services/x META-INF/a.SF"
            .to_vec();
        let now = String::from_utf8(super::without_signatures(jar)).unwrap();
        assert_eq!(
            now,
            "XETA-INF/MANIFEST.MF XETA-INF/ECLIPSE_.SF XETA-INF/ECLIPSE_.RSA META-INF/services/x META-INF/a.SF"
        );
    }
}
