//! What `AccessController` asks the JVM: whose code is on the stack, up to who last called `doPrivileged`.
//!
//! All else about permissions is the JDK's own Java code. 24 and later ask nothing, as they have no SecurityManager.

use crate::jvm::link::{call, SPECIAL, STATICALLY};
use crate::jvm::loaders::stands_in;
use crate::jvm::native::files::Code;
use crate::jvm::Ins::{self, *};
use crate::jvm::{ClassLibrary, Element, Jvm, Method, Ref, Thread};

const CONTROLLER: &str = "java/security/AccessController";
const CONTEXT: &str = "java/security/AccessControlContext";
const DOMAIN: &str = "java/security/ProtectionDomain";
/// The JDK's has a `doPrivileged` in it if there is a SecurityManager. The JVM has code of its own for it.
const OF_MODULE: &str = "jdk/internal/loader/BuiltinClassLoader.findClassInModuleOrNull(";

/// Whose permissions a class has: null is the JDK's, which may do all.
#[derive(Clone, Copy, PartialEq, Debug)]
enum Domain {
    /// What it was defined with.
    Given(i64),
    /// All classes of the class path have the same.
    ClassPath,
}

/// Frames up to a `doPrivileged`: OpenJ9 tells of several if one was given permissions, as those only add a limit.
#[derive(Default)]
struct Part {
    context: i64,
    permissions: i64,
    /// So many of the frames come before its end.
    to: usize,
}

impl Jvm {
    /// The class itself, or a lambda's host: that has its domain.
    fn has_domain(&self, c: u32) -> u32 {
        self.class_names.get(stands_in(&self.classes[c as usize].name).as_str()).copied().unwrap_or(c)
    }

    fn domain_of(&self, c: u32) -> Option<Domain> {
        let c = self.has_domain(c);
        let of = &self.classes[c as usize];
        if let Some(d) = self.domains.get(&c) {
            return (*d != 0).then_some(Domain::Given(*d));
        }
        let programs = of.file.as_ref().map_or_else(|| self.is_programs(&of.name), |f| f.program);
        (programs && !of.is_hidden() && self.loader_object(&of.name) == 0).then_some(Domain::ClassPath)
    }

    /// The classes whose domains are to be told, each domain once.
    fn each_once(&self, classes: &[u32]) -> Vec<u32> {
        let mut seen = vec![];
        let is_new = |c: &u32| {
            let d = self.domain_of(*c);
            let new = d.is_some() && !seen.contains(&d);
            seen.push(d);
            new
        };
        classes.iter().copied().filter(is_new).collect()
    }

    /// Leaves a class's domain, or null.
    fn domain_code(&mut self, c: Option<u32>) -> Vec<Ins> {
        let told = c.map(|c| self.has_domain(c)).filter(|c| self.domain_of(*c).is_some());
        let Some(c) = told else { return vec![Const(0)] };
        let of = call(SPECIAL, "java/lang/Class", "getProtectionDomain0()Ljava/security/ProtectionDomain;");
        let of = match self.class_library {
            ClassLibrary::Semeru => Call(self.domain_asked()),
            ClassLibrary::OpenJdk | ClassLibrary::Android => self.refer(of),
        };
        vec![Const(self.mirror(c)), of]
    }

    /// The method that makes the domain of the class path and leaves it, as the JDK's loader does it before it defines
    /// the first class from there. The program's classes are all from its one directory.
    pub(crate) fn makes_class_paths_domain(&mut self) -> u32 {
        const MAKES: &str = "the class path's domain";
        if let Some(m) = self.method_names.get(MAKES) {
            return *m;
        }
        let (url, source) = ("java/net/URL", "java/security/CodeSource");
        let app = call(STATICALLY, "jdk/internal/loader/ClassLoaders", "appClassLoader()Ljava/lang/ClassLoader;");
        let domain = "getProtectionDomain(Ljava/security/CodeSource;)Ljava/security/ProtectionDomain;";
        let code = [
            self.refer(app),
            self.refer(Ref::New(source.into())),
            Dup(1, 0),
            self.refer(Ref::New(url.into())),
            Dup(1, 0),
            self.refer(Ref::Text("file:/app/".into())),
            self.refer(call(SPECIAL, url, "<init>(Ljava/lang/String;)V")),
            Const(0),
            self.refer(call(SPECIAL, source, "<init>(Ljava/net/URL;[Ljava/security/CodeSigner;)V")),
            self.refer(call(SPECIAL, "java/security/SecureClassLoader", domain)),
            Dup(1, 0),
            SetClassPathsDomain,
            ReturnValue,
        ];
        self.made(MAKES, 0, 0, code.to_vec())
    }

    /// The method that leaves a class's domain, where the class library has none of this name.
    pub(crate) fn domain_asked(&mut self) -> u32 {
        const ASKED: &str = "a class's domain, or null if it is the boot loader's";
        if let Some(m) = self.method_names.get(ASKED) {
            return *m;
        }
        let code = self.native("java/lang/Class.getProtectionDomain0()Ljava/security/ProtectionDomain;");
        self.made(ASKED, 1, 2, code.expect("in every version"))
    }

    /// Leaves an array of the domains of `classes`, after `first`, with as many places as `size`.
    fn domains_code(&mut self, of: &str, first: &[Vec<Ins>], classes: &[u32], size: usize) -> Vec<Ins> {
        let mut code = vec![Const(size as i64), self.refer(Ref::NewArray(format!("[L{of};")))];
        let rest: Vec<_> = classes.iter().map(|c| self.domain_code(Some(*c))).collect();
        for (i, value) in (0..).zip(first.iter().chain(&rest)) {
            code.extend([Dup(1, 0), Const(i)]);
            code.extend(value);
            code.push(PutElement(Element::Reference));
        }
        code
    }
}

/// Reflection's own frames, which OpenJ9 doesn't take for a caller.
fn reflects(jvm: &Jvm, m: &Method) -> bool {
    const THESE: [&str; 2] = ["java/lang/reflect/Method.invoke(", "java/lang/invoke/MethodHandle.invokeWithArguments("];
    let accessor = jvm.class_names.get("jdk/internal/reflect/MethodAccessor");
    THESE.iter().any(|t| m.name.starts_with(t))
        || accessor.is_some_and(|a| jvm.classes[m.class as usize].all.contains(a))
}

impl Thread {
    /// The Java methods that this thread is in, the innermost first, but none that is native, and each frame's place if it
    /// has one of its own. A virtual thread's are only its own.
    fn callers(&self, jvm: &Jvm) -> Vec<(Option<u32>, u32)> {
        let from = self.entries.iter().rev().find(|e| e.is_virtual).map_or(0, |e| e.frame as usize + 1);
        let counts = |m: u32| {
            let is_told = jvm.is_told(m, true) || jvm.classes[jvm.methods[m as usize].class as usize].is_hidden();
            is_told && jvm.methods[m as usize].flags & 0x100 == 0
        };
        let all = self.told(jvm, from, self.frames.len()).map(|(i, (m, _))| (i, m)).filter(|f| counts(f.1));
        let mut all: Vec<_> = all.collect();
        all.reverse();
        all
    }

    fn argument(&self, frame: Option<u32>, n: u32) -> i64 {
        frame.map_or(0, |f| self.slots[(self.frames[f as usize].base + n) as usize])
    }

    /// HotSpot's: an AccessControlContext of the domains up to the caller of the last `doPrivileged`, and what that was
    /// given; or null if only the JDK's code is there, below such a call that was given none. Pushes what the method that
    /// makes it takes.
    pub(crate) fn access_context(&mut self, jvm: &mut Jvm) -> u32 {
        let mut classes = vec![];
        let mut privileged = None;
        for (frame, m) in self.callers(jvm) {
            let of = &jvm.methods[m as usize];
            if of.name.strip_prefix(CONTROLLER).is_some_and(|m| m.starts_with(".executePrivileged(")) {
                // It is given the action, the context and the caller of `doPrivileged`.
                let caller = self.argument(frame, 2);
                classes.extend(jvm.mirrored(caller).ok());
                privileged = Some(self.argument(frame, 1));
                break;
            }
            classes.push(of.class);
            if of.name.starts_with(OF_MODULE) {
                privileged = Some(0);
                break;
            }
        }
        // Only the same one twice in a row is left out.
        let mut last = None;
        let mut is_new = |c: &u32| {
            let d = jvm.domain_of(*c);
            let new = d.is_some() && d != last;
            last = d.or(last);
            new
        };
        classes.retain(|c| is_new(c));
        self.slots.push(privileged.unwrap_or(0));
        let name = format!("the access of {classes:?}, privileged: {:?}", privileged.map(|p| p != 0));
        if let Some(m) = jvm.method_names.get(name.as_str()) {
            return *m;
        }
        let code = if classes.is_empty() && privileged == Some(0) {
            vec![Const(0), ReturnValue]
        } else {
            let [context, given, is, trusted] = [
                ("context", format!("[L{DOMAIN};")),
                ("privilegedContext", format!("L{CONTEXT};")),
                ("isPrivileged", "Z".into()),
                ("isAuthorized", "Z".into()),
            ]
            .map(|(name, d)| jvm.put(CONTEXT, name, &d));
            let domains = match classes.len() {
                0 => vec![Const(0)],
                n => jvm.domains_code(DOMAIN, &[], &classes, n),
            };
            let mut code = Code::new(&[jvm.refer(Ref::New(CONTEXT.into())), SetLocal(1), Local(1)]);
            code.add(&domains).add(&[context, Local(1), Local(0), given]);
            code.add(&[Local(1), Const(privileged.is_some() as i64), is, Local(1), Const(1), trusted]);
            code.add(&[Local(1), ReturnValue]).end()
        };
        jvm.made(&name, 1, 2, code)
    }

    /// OpenJ9's: an array of the context, of the domain of who called the last `doPrivileged`, and of all domains up to
    /// there, whose length can't be divided by three; or, if a `doPrivileged` was given permissions, three for each such
    /// part of the stack: its context, its domains and those permissions.
    pub(crate) fn access_snapshot(&mut self, jvm: &mut Jvm, skip: usize, combines: bool, inherited: i64) -> u32 {
        const OBJECT: &str = "java/lang/Object";
        let (mut classes, mut parts): (Vec<u32>, Vec<Part>) = (vec![], vec![]);
        let mut context = inherited;
        // The first that isn't reflection's; and whether the caller of a `doPrivileged` is looked for, and of which kind.
        let (mut first, mut full, mut limited) = (None, false, false);
        for (frame, m) in self.callers(jvm).into_iter().skip(skip) {
            let of = &jvm.methods[m as usize];
            classes.push(of.class);
            if jvm.member_of(of).is_some_and(|m| m.veiled) {
                continue;
            }
            if first.is_none() || full || limited {
                if reflects(jvm, of) {
                    continue;
                }
                if first.is_none() {
                    first = Some(classes.len());
                } else if full {
                    break;
                } else if let Some(p) = parts.last_mut() {
                    p.to = classes.len();
                    limited = false;
                }
            }
            let does = match of.name.strip_prefix(CONTROLLER).and_then(|m| m.strip_prefix(".doPrivileged(")) {
                Some(does) => does,
                None if of.name.starts_with(OF_MODULE) => "Ljava/security/PrivilegedAction;)",
                None => continue,
            };
            let takes = does.split(')').next().unwrap_or("").matches(';').count();
            let given = if takes > 1 { self.argument(frame, 1) } else { 0 };
            limited = takes > 2;
            full = !limited;
            if limited || !parts.is_empty() {
                let permissions = if limited { self.argument(frame, 2) } else { 0 };
                parts.push(Part { context: given, permissions, to: 0 });
            } else {
                context = given;
            }
        }
        match parts.last_mut() {
            Some(p) if p.permissions != 0 => {
                parts.push(Part { context: inherited, permissions: 0, to: classes.len() });
            }
            Some(p) => p.to = classes.len(),
            None => {}
        }
        let first = first.and_then(|n| classes.get(n - 1).copied());
        match &parts[..] {
            [] => self.slots.push(context),
            parts => self.slots.extend(parts.iter().flat_map(|p| [p.context, p.permissions])),
        }
        let of: Vec<_> = classes.iter().map(|c| (c, jvm.domain_of(*c))).collect();
        let ends: Vec<_> = parts.iter().map(|p| p.to).collect();
        let name = format!("the access of {of:?}, in parts {ends:?}, combines: {combines}, first: {first:?}");
        if let Some(m) = jvm.method_names.get(name.as_str()) {
            return *m;
        }
        let mut code;
        if parts.is_empty() {
            let caller = jvm.domain_code(classes.last().copied());
            let (then, size) = match combines {
                true => (vec![jvm.domain_code(first)], 4),
                false => (vec![], 2 + classes.len() + usize::from((2 + classes.len()) % 3 == 0)),
            };
            let rest = if combines { vec![] } else { jvm.each_once(&classes) };
            let before = [vec![vec![Local(0)], caller], then].concat();
            code = jvm.domains_code(OBJECT, &before, &rest, size);
            code.push(ReturnValue);
        } else {
            code = vec![Const(parts.len() as i64 * 3), jvm.refer(Ref::NewArray(format!("[L{OBJECT};")))];
            let mut from = 0;
            for (i, p) in parts.iter().enumerate() {
                let caller = |to: usize| to.checked_sub(1).and_then(|at| classes.get(at).copied());
                let ends = jvm.domain_code(caller(p.to));
                let domains = match (combines, i) {
                    (true, 0) => {
                        let first = jvm.domain_code(first);
                        jvm.domains_code(OBJECT, &[ends, first], &[], 2)
                    }
                    (true, _) => ends,
                    (false, _) => {
                        let told = jvm.each_once(&classes[..p.to.max(from)]);
                        let before = jvm.each_once(&classes[..from]).len();
                        jvm.domains_code(OBJECT, &[ends], &told[before..], 1 + p.to.saturating_sub(from))
                    }
                };
                from = p.to.max(from);
                let i = i as i64;
                let n = i as u16 * 2;
                for (at, value) in [(0, vec![Local(n)]), (1, domains), (2, vec![Local(n + 1)])] {
                    code.extend([Dup(1, 0), Const(i * 3 + at)]);
                    code.extend(value);
                    code.push(PutElement(Element::Reference));
                }
            }
            code.push(ReturnValue);
        }
        let takes = 1.max(parts.len() as u32 * 2);
        jvm.made(&name, takes, takes, code)
    }

    /// OpenJ9's: the domain of the method that called, `skip` frames further out, but for reflection.
    pub(crate) fn callers_domain(&self, jvm: &mut Jvm, skip: usize) -> u32 {
        let is_real = |m: &Method| !jvm.member_of(m).is_some_and(|m| m.veiled) && !reflects(jvm, m);
        let all = self.callers(jvm).into_iter().skip(skip).map(|(_, m)| &jvm.methods[m as usize]);
        let found = all.into_iter().find(|m| is_real(m)).map(|m| m.class);
        let name = format!("the domain of {found:?}: {:?}", found.and_then(|c| jvm.domain_of(c)));
        if let Some(m) = jvm.method_names.get(name.as_str()) {
            return *m;
        }
        let mut code = jvm.domain_code(found);
        code.push(ReturnValue);
        jvm.made(&name, 0, 0, code)
    }
}
