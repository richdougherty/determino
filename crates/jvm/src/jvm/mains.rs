//! Which method a program begins with, if it isn't a `public static void main(String[])`: from JDK 25 on, and with 21's
//! preview features, it can also be one without arguments, or one of an object (JLS 12.1.4 of 25).
//!
//! The JDK's own code of the launcher looks for it again then, and has the words for what is wrong.

use crate::jvm::link::{call, STATICALLY};
use crate::jvm::native::files::{label, Code};
use crate::jvm::version::Version;
use crate::jvm::{If, Ins, Jvm, Ref};
use serde::{Deserialize, Serialize};
use Ins::*;

const STATIC: u16 = 8;
const PRIVATE: u16 = 2;
const PUBLIC: u16 = 1;
const WITH: &str = "main([Ljava/lang/String;)V";
const WITHOUT: &str = "main()V";

/// What is asked of the class whose Class object is on the stack.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum MainOf {
    /// Whether the method that it begins with is static.
    IsStatic,
    /// Its constructor without arguments is called.
    Constructor,
    /// That method is called. The array of arguments is above its object; it goes if the method takes none.
    Call,
}

impl Jvm {
    fn main_here(&self, c: u32, which: &str) -> Option<u32> {
        self.method_names.get(format!("{}.{which}", self.classes[c as usize].name).as_str()).copied()
    }

    /// The method that a program begins with whose main class this is.
    pub(crate) fn main_of(&self, c: u32) -> Option<u32> {
        let chain = || std::iter::successors(Some(c), |c| self.classes[*c as usize].above);
        let flags = |m: &u32| self.methods[*m as usize].flags;
        let is_shared = |m: &u32| flags(m) & PRIVATE == 0;
        let first = |which: &str| chain().find_map(|c| self.main_here(c, which));
        let usual = || chain().filter_map(|c| self.main_here(c, WITH)).find(|m| flags(m) & (PUBLIC | STATIC) == 9);
        if self.version > Version(21) {
            let public = chain().filter_map(|c| self.main_here(c, WITH)).find(|m| flags(m) & PUBLIC != 0);
            return public.or_else(|| first(WITH).filter(is_shared)).or_else(|| first(WITHOUT).filter(is_shared));
        }
        if self.version < Version(21) || !self.previews {
            return usual();
        }
        // A static one counts only in the class itself.
        let its = |c: u32, is_static: bool| {
            let all = [WITH, WITHOUT].into_iter().filter_map(move |which| self.main_here(c, which));
            all.filter(is_shared).find(|m| (flags(m) & STATIC != 0) == is_static)
        };
        its(c, true).or_else(|| chain().find_map(|c| its(c, false)))
    }

    /// The same, if it is a `public static void main(String[])`.
    pub(crate) fn usual_main(&self, c: u32) -> Option<u32> {
        let is_usual = |m: &u32| {
            let m = &self.methods[*m as usize];
            m.flags & (PUBLIC | STATIC) == PUBLIC | STATIC && m.name.ends_with(WITH)
        };
        self.main_of(c).filter(is_usual)
    }

    /// A method that takes the arguments, has the JDK's launcher look for another main or say what is wrong, and begins with it.
    pub(crate) fn looks_for_main(&mut self) -> u32 {
        const LAUNCHER: &str = "sun/launcher/LauncherHelper";
        let mirror = self.refer(Ref::Mirror(self.main.replace('.', "/")));
        let output = self.refer(call(STATICALLY, LAUNCHER, "initOutput(Z)V"));
        let check = if self.version > Version(21) { "validateMainMethod" } else { "validateMainClass" };
        let check = self.refer(call(STATICALLY, LAUNCHER, &format!("{check}(Ljava/lang/Class;)V")));
        let code = [Const(1), output, mirror, check, mirror, InitClass, Local(0), mirror, CallMain, Return];
        self.made("the launcher's search for main", 1, 1, code.to_vec())
    }

    /// The JDK's launcher looks for the main class again, in vain, and says so. It takes what `usual` takes.
    pub(crate) fn tells_of_no_main_class(&mut self, usual: u32) -> u32 {
        const LAUNCHER: &str = "sun/launcher/LauncherHelper";
        let check = "checkAndLoadMain(ZILjava/lang/String;)Ljava/lang/Class;";
        let check = self.refer(call(STATICALLY, LAUNCHER, check));
        let main = self.refer(Ref::Main);
        let code = [Const(1), Const(1), main, check, Pop(1), Local(0), Local(1), Call(usual), Return];
        self.made("the launcher's words for no main class", 2, 2, code.to_vec())
    }

    /// A method that takes the arguments and the Class object, makes an object if there must be one, and calls its main.
    pub(crate) fn runs_other_main(&mut self) -> u32 {
        let mut code = Code::new(&[Local(1), Main(MainOf::IsStatic), If(self::If::Ne, label(0))]);
        code.add(&[Local(1), NewOfClass, SetLocal(2), Local(2), Local(1), Main(MainOf::Constructor)]);
        code.add(&[Local(2), Local(0), Local(1), Main(MainOf::Call), Return]);
        let code = code.mark(0).add(&[Local(0), Local(1), Main(MainOf::Call), Return]).end();
        self.made("the launcher's call of main", 2, 3, code)
    }
}
