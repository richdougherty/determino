//! What the management beans ask of the JVM: its memory and its options.

use crate::jvm::layout::Width;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::SPARE;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use Ins::*;

/// An option's value.
enum Value {
    Yes(bool),
    Long(i64),
}

impl Jvm {
    /// Returns what the memory's usage is, of the heap if the first local is 1: what it began with, what is used, what
    /// there is, and no maximum if nobody set one. Simple: of what isn't the heap, nothing is counted.
    pub(crate) fn memory_usage(&mut self, first: &[Ins]) -> Vec<Ins> {
        const USAGE: &str = "java/lang/management/MemoryUsage";
        let new = self.refer(Ref::New(USAGE.into()));
        let init = self.refer(call(SPECIAL, USAGE, "<init>(JJJJ)V"));
        // Locals 2: used; 4: what there is.
        let mut code = Code::new(first);
        code.add(&[ConstWide(0), SetLocal(3), SetLocal(2)]);
        code.add(&[Local(1), If(self::If::Eq, label(0)), Used, SetLocal(3), SetLocal(2)]).mark(0);
        match self.heap {
            0 => code.add(&[LocalWide(2), ConstWide(SPARE), Do(Ty::Long, self::Do::Add)]),
            all => code.add(&[ConstWide(all as i64)]),
        };
        let most = if self.heap == 0 { -1 } else { self.heap as i64 };
        code.add(&[SetLocal(5), SetLocal(4), new, Dup(1, 0), ConstWide(0), LocalWide(2), LocalWide(4)]);
        code.add(&[ConstWide(most), init, ReturnValue]).end()
    }

    /// There is one heap that isn't in parts, and beside it what holds the classes. Simple: none has a limit to watch.
    pub(crate) fn memory_pools(&mut self) -> Vec<Ins> {
        let make = "createMemoryPool(Ljava/lang/String;ZJJ)Ljava/lang/management/MemoryPoolMXBean;";
        let make = self.refer(call(STATICALLY, "sun/management/ManagementFactoryHelper", make));
        let mut code = vec![Const(2), self.refer(Ref::NewArray("[Ljava/lang/management/MemoryPoolMXBean;".into()))];
        for (n, name) in [(0, "Heap"), (1, "Metaspace")] {
            code.extend([Dup(1, 0), Const(n), self.refer(Ref::Text(name.into())), Const((n == 0) as i64)]);
            code.extend([ConstWide(-1), ConstWide(-1), make, PutElement(Element::Reference)]);
        }
        code.push(ReturnValue);
        code
    }

    /// The options that say something about this JVM; one of HotSpot's that isn't here is as one that no JVM has.
    fn vm_options(&self) -> Vec<(&'static str, Value, &'static str)> {
        let most = if self.heap == 0 { i64::MAX } else { self.heap as i64 };
        let mut options = vec![
            ("CompactStrings", Value::Yes(self.strings_are_compact()), "DEFAULT"),
            ("MaxDirectMemorySize", Value::Long(0), "DEFAULT"),
            ("MaxHeapSize", Value::Long(most), if self.heap == 0 { "ERGONOMIC" } else { "VM_CREATION" }),
        ];
        if self.width == Width::Bits64 {
            options.extend([
                ("ObjectAlignmentInBytes", Value::Long(8), "DEFAULT"),
                ("UseCompressedClassPointers", Value::Yes(true), "DEFAULT"),
                ("UseCompressedOops", Value::Yes(true), "ERGONOMIC"),
            ]);
        }
        options
    }

    pub(crate) fn how_many_options(&self) -> i64 {
        self.vm_options().len() as i64
    }

    /// Puts into the array in local 1 a new Flag for each name in local 0 that is an option's, or for all if that is null.
    /// Returns how many. None can be changed.
    pub(crate) fn finds_options(&mut self) -> Vec<Ins> {
        const FLAG: &str = "com/sun/management/internal/Flag";
        const ORIGIN: &str = "com/sun/management/VMOption$Origin";
        let made = format!("<init>(Ljava/lang/String;Ljava/lang/Object;ZZL{ORIGIN};)V");
        let new = [self.refer(Ref::New(FLAG.into())), Dup(1, 0)];
        let init = self.refer(call(SPECIAL, FLAG, &made));
        let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
        // Locals 3: at which it is; 4: how many were found.
        let mut code = Code::new(&[Const(0), SetLocal(3), Const(0), SetLocal(4)]);
        code.mark(0).add(&[Local(3), Local(2), IfTwo(self::If::Ge, label(1))]);
        for (n, (name, value, origin)) in (0..).zip(self.vm_options()) {
            let (all, found, next) = (label(3 * n + 2), label(3 * n + 3), label(3 * n + 4));
            let name = self.refer(Ref::Text(name.into()));
            code.add(&[Local(0), If(self::If::Eq, all), name, Local(0), Local(3), GetElement(Element::Reference)]);
            code.add(&[equals, If(self::If::Eq, next), Goto(found)]);
            code.mark(3 * n + 2).add(&[Local(3), Const(n as i64), IfTwo(self::If::Ne, next)]);
            code.mark(3 * n + 3).add(&[Local(1), Local(3)]).add(&new).add(&[name]);
            match value {
                Value::Yes(yes) => {
                    let boxed = call(STATICALLY, "java/lang/Boolean", "valueOf(Z)Ljava/lang/Boolean;");
                    code.add(&[Const(yes as i64), self.refer(boxed)]);
                }
                Value::Long(long) => {
                    let boxed = call(STATICALLY, "java/lang/Long", "valueOf(J)Ljava/lang/Long;");
                    code.add(&[ConstWide(long), self.refer(boxed)]);
                }
            }
            let origin = self.field_of(0xb2, ORIGIN, origin, &format!("L{ORIGIN};"));
            // Not to be changed, and there for everyone.
            code.add(&[Const(0), Const(1), origin, init, PutElement(Element::Reference), Inc(4, 1)]);
            code.mark(3 * n + 4);
        }
        code.add(&[Inc(3, 1), Goto(label(0))]).mark(1).add(&[Local(4), ReturnValue]).end()
    }
}
