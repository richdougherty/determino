//! Whose assertions are on: the options `-ea` and `-da`, with a class, with a package and all below it (`name...`), or for
//! all classes of the program; and `-esa` and `-dsa` for the JDK's own. All that a program says itself to a loader is Java
//! code. On OpenJ9 all is: that reads the options.

use crate::jvm::native::files::Code;
use crate::jvm::Ins::{self, *};
use crate::jvm::{Element, Jvm, Ref};
use serde::{Deserialize, Serialize};

const USER: [&str; 4] = ["-ea", "-enableassertions", "-da", "-disableassertions"];
const SYSTEM: [&str; 4] = ["-esa", "-enablesystemassertions", "-dsa", "-disablesystemassertions"];

/// What HotSpot remembers of them. A later option for the same name counts.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Asserts {
    user: bool,
    system: bool,
    /// With slashes, in the options' order.
    classes: Vec<(String, bool)>,
    packages: Vec<(String, bool)>,
    /// Whether there was any such option.
    pub(crate) said: bool,
}

pub(crate) fn is_of_assertions(text: &str) -> bool {
    SYSTEM.contains(&text) || USER.contains(&text.split(':').next().unwrap_or_default())
}

impl Asserts {
    pub(crate) fn option(&mut self, text: &str) {
        self.said = true;
        let on = text.starts_with("-e");
        match text.split_once(':') {
            None if SYSTEM.contains(&text) => self.system = on,
            None => self.user = on,
            Some((_, name)) => {
                let name = name.replace('.', "/");
                match name.strip_suffix("///") {
                    Some(package) => self.packages.push((package.into(), on)),
                    None => self.classes.push((name, on)),
                }
            }
        }
    }

    /// The nearest that says something of it: the class, its package, one above that; or what holds for all.
    pub(crate) fn has(&self, class: &str, is_system: bool) -> bool {
        let last = |all: &[(String, bool)], name: &str| all.iter().rev().find(|o| o.0 == name).map(|o| o.1);
        if let Some(on) = last(&self.classes, class) {
            return on;
        }
        let mut package = class.rsplit_once('/').map_or("", |c| c.0);
        loop {
            if let Some(on) = last(&self.packages, package) {
                return on;
            }
            match package.rsplit_once('/') {
                Some((above, _)) => package = above,
                None => return if is_system { self.system } else { self.user },
            }
        }
    }
}

impl Jvm {
    /// What a loader asks when the program begins to say something of assertions itself: all that the options said.
    pub(crate) fn directives(&mut self) -> Vec<Ins> {
        const DIRECTIVES: &str = "java/lang/AssertionStatusDirectives";
        let asserts = self.choices.asserts.clone();
        let mut code = Code::new(&[self.refer(Ref::New(DIRECTIVES.into())), SetLocal(0)]);
        for (all, names, on) in
            [(asserts.classes, "classes", "classEnabled"), (asserts.packages, "packages", "packageEnabled")]
        {
            let n = all.len() as i64;
            let shown: Vec<_> = all.iter().map(|o| o.0.replace('/', ".")).collect();
            let shown: Vec<_> = (0..).zip(shown.iter().map(String::as_str)).collect();
            let mut names_there = self.texts(n, &shown);
            names_there.pop();
            code.add(&[Local(0)]).add(&names_there);
            code.add(&[self.put(DIRECTIVES, names, "[Ljava/lang/String;"), Local(0), Const(n)]);
            code.add(&[self.refer(Ref::NewArray("[Z".into()))]);
            for (i, o) in (0..).zip(&all) {
                code.add(&[Dup(1, 0), Const(i), Const(o.1 as i64), PutElement(Element::Byte)]);
            }
            code.add(&[self.put(DIRECTIVES, on, "[Z")]);
        }
        code.add(&[Local(0), Const(asserts.user as i64), self.put(DIRECTIVES, "deflt", "Z"), Local(0), ReturnValue])
            .end()
    }
}

#[cfg(test)]
mod tests {
    use super::Asserts;

    #[test]
    fn the_nearest_option_counts() {
        let mut a = Asserts::default();
        for o in ["-ea:a.b...", "-da:a.b.c...", "-ea:a.b.c.D", "-esa", "-da:..."] {
            a.option(o);
        }
        let has = |class| a.has(class, false);
        assert!(has("a/b/X") && has("a/b/d/X") && has("a/b/c/D"));
        assert!(!has("a/b/c/X") && !has("a/b/c/d/X") && !has("a/X") && !has("X"));
        assert!(a.has("java/lang/X", true) && !a.has("a/X", false));
        a.option("-ea");
        // The package without a name has an option of its own.
        assert!(a.has("a/X", false) && !a.has("X", false));
        a.option("-da:a.b.c.D");
        assert!(!a.has("a/b/c/D", false));
    }
}
