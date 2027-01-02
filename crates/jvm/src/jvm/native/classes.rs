//! The code of `Class`, of class loaders and of reflection.

use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::plain;
use crate::jvm::modules::Told;
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::reflect::Told as OfMember;
use crate::jvm::native::*;
use crate::jvm::{About, ClassLibrary, Do, Element, Flavour, If, Ins, Jvm, PoolKind, Ref, Ty};
use crate::memory::hotspot::Stays;
use Ins::*;

impl Jvm {
    pub(super) fn classes_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        Some(match (class, method) {
            // The JVM keeps in fields of the Class what this one knows by itself; so these have a body.
            ("java/lang/Class", "descriptorString()Ljava/lang/String;") => vec![Local(0), Descriptor, ReturnValue],
            ("java/lang/Class", "getComponentType()Ljava/lang/Class;" | "componentType()Ljava/lang/Class;") => {
                vec![Local(0), ComponentType, ReturnValue]
            }
            ("java/lang/Class", "desiredAssertionStatus0(Ljava/lang/Class;)Z") => {
                vec![Local(0), AboutClass(About::Asserts), ReturnValue]
            }
            // A JVM that is released tells no value of its own there.
            ("java/lang/invoke/MethodHandleNatives", "getNamedCon(I[Ljava/lang/Object;)I") => {
                vec![Const(0), ReturnValue]
            }
            ("jdk/internal/misc/VM", "getRuntimeArguments()[Ljava/lang/String;") => {
                let all = self.given.clone();
                let all: Vec<_> = (0..).zip(all.iter().map(String::as_str)).collect();
                match all.len() {
                    0 => vec![Const(0), ReturnValue],
                    n => self.texts(n as i64, &all),
                }
            }
            ("java/lang/ClassLoader", "retrieveDirectives()Ljava/lang/AssertionStatusDirectives;") => self.directives(),
            ("java/lang/Class", "initClassName()Ljava/lang/String;") => {
                let name = self.put(class, "name", STRING);
                vec![Local(0), Local(0), ClassName, Dup(1, 0), SetLocal(1), name, Local(1), ReturnValue]
            }
            ("java/lang/Class", "isInstance(Ljava/lang/Object;)Z") => vec![Local(0), Local(1), IsInstance, ReturnValue],
            ("java/lang/Class", "isAssignableFrom(Ljava/lang/Class;)Z") => {
                vec![Local(0), Local(1), IsAssignable, ReturnValue]
            }
            ("java/lang/Class", "isArray()Z") => vec![Local(0), IsArray, ReturnValue],
            ("java/lang/Class", "isInterface()Z") => vec![Local(0), IsInterface, ReturnValue],
            ("java/lang/Class", "isPrimitive()Z") => vec![Local(0), IsPrimitive, ReturnValue],
            ("java/lang/Class", "getNestHost0()Ljava/lang/Class;") => vec![Local(0), HostOf, ReturnValue],
            ("java/lang/Class", "getNestMembers0()[Ljava/lang/Class;") => {
                vec![Local(0), HostOf, AboutClass(About::Nest), ReturnValue]
            }
            ("java/lang/Class", "getSigners()[Ljava/lang/Object;") => {
                let copy = self.refer(call(VIRTUAL, "java/lang/Object", "clone()Ljava/lang/Object;"));
                let mut code = Code::new(&[Local(0), Signers, SetLocal(0), Local(0), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), copy, ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            ("java/lang/Class", "setSigners([Ljava/lang/Object;)V") => vec![Local(0), Local(1), SetSigners, Return],
            ("java/lang/Class", "isHidden()Z") => vec![Local(0), AboutClass(About::Hidden), ReturnValue],
            ("java/lang/Class", "getSuperclass()Ljava/lang/Class;") => vec![Local(0), Superclass, ReturnValue],
            ("java/lang/Class", "getPrimitiveClass(Ljava/lang/String;)Ljava/lang/Class;") => {
                vec![Local(0), PrimitiveClass, ReturnValue]
            }
            (
                "java/lang/Class",
                "forName0(Ljava/lang/String;ZLjava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/Class;",
            ) => {
                let hears = self.hearing();
                let missing = "java/lang/ClassNotFoundException";
                let (new, init) = (
                    self.refer(Ref::New(missing.into())),
                    self.refer(call(SPECIAL, missing, "<init>(Ljava/lang/String;)V")),
                );
                let mut code = Code::new(&[Local(2), LoaderNumber, If(self::If::Eq, label(2))]);
                code.add(&[Local(0), hears, Local(2), LoadedBy(true), SetLocal(4), Goto(label(3))]).mark(2);
                code.add(&[Local(0), hears, ClassForName, SetLocal(4), Local(4), If(self::If::Eq, label(3))]);
                code.add(&[Local(2), Local(4), Modules(Told::Finds), If(self::If::Ne, label(3))]);
                code.add(&[Const(0), SetLocal(4)]).mark(3).add(&[Local(4)]);
                code.add(&[If(self::If::Ne, label(0)), Local(2), If(self::If::Ne, label(4))]);
                // Then it is the JVM that says so, in its own way.
                let replace = self.refer(call(VIRTUAL, "java/lang/String", "replace(CC)Ljava/lang/String;"));
                // OpenJ9 names what the array holds there too.
                match self.flavour {
                    Flavour::HotSpot => {
                        code.add(&[
                            Local(0),
                            Const('.' as i64),
                            Const('/' as i64),
                            replace,
                            SetLocal(0),
                            Goto(label(5)),
                        ]);
                    }
                    Flavour::OpenJ9 | Flavour::Art => {}
                }
                // A loader was asked for the class of what the array holds.
                let part = self.refer(call(VIRTUAL, "java/lang/String", "substring(II)Ljava/lang/String;"));
                let length = self.refer(call(VIRTUAL, "java/lang/String", "length()I"));
                code.mark(4).add(&[Local(0), hears, ElementFrom, SetLocal(5)]);
                code.add(&[Local(5), Const(-2), IfTwo(self::If::Eq, label(8))]);
                code.add(&[Local(5), If(self::If::Lt, label(7)), Local(5), If(self::If::Eq, label(5)), Goto(label(9))]);
                code.mark(8).add(&[
                    Local(0),
                    Const('.' as i64),
                    Const('/' as i64),
                    replace,
                    SetLocal(0),
                    Goto(label(7)),
                ]);
                code.mark(9);
                code.add(&[Local(0), Local(5), Local(0), length, Const(-1), Ins::Do(Ty::Int, Do::Add), part]);
                code.add(&[SetLocal(0)]).mark(5);
                let load = "loadClass(Ljava/lang/String;)Ljava/lang/Class;";
                let load = self.refer(call(VIRTUAL, "java/lang/ClassLoader", load));
                match self.class_library {
                    ClassLibrary::OpenJdk | ClassLibrary::Android => {
                        // One of the JDK's says that itself. One of the program's was asked above.
                        code.add(&[Local(2), If(self::If::Eq, label(7)), Local(2), LoaderNumber]);
                        code.add(&[If(self::If::Ne, label(7)), Local(2), Local(0), load, Pop(1)]);
                    }
                    ClassLibrary::Semeru => {
                        // Its loader says that itself, also that of the JVM.
                        let boot = self.field_of(
                            0xb2,
                            "java/lang/ClassLoader",
                            "bootstrapClassLoader",
                            "Ljava/lang/ClassLoader;",
                        );
                        code.add(&[Local(2), If(self::If::Ne, label(6)), boot, SetLocal(2)]).mark(6);
                        code.add(&[Local(2), Local(0), load, Pop(1)]);
                    }
                }
                code.mark(7).add(&[new, Dup(1, 0), Local(0), init, Throw]).mark(0);
                code.add(&[Local(1), If(self::If::Eq, label(1)), Local(4), InitClass]).mark(1);
                code.add(&[Local(4), ReturnValue]).end()
            }
            // The program's classes are all from its one directory.
            ("java/lang/Class", "getProtectionDomain0()Ljava/security/ProtectionDomain;") => {
                let mut code = Code::new(&[Local(0), AboutClass(About::Domain), Dup(1, 0), SetLocal(1)]);
                code.add(&[If(self::If::Eq, label(1)), Local(1), ReturnValue]).mark(1);
                // What was made of bytes has only what it was given then.
                code.add(&[Local(0), AboutClass(About::Hidden), If(self::If::Ne, label(2))]);
                code.add(&[Local(0), AboutClass(About::Loader), If(self::If::Ne, label(2))]);
                code.add(&[Local(0), AboutClass(About::Program), If(self::If::Ne, label(0))]).mark(2);
                code.add(&[Const(0), ReturnValue]).mark(0);
                code.add(&[ClassPathsDomain, Dup(1, 0), If(self::If::Eq, label(3)), ReturnValue]).mark(3);
                code.add(&[Pop(1), Call(self.makes_class_paths_domain()), ReturnValue]).end()
            }
            // It reads a field that the JVM would have filled.
            ("java/lang/Class", "getProtectionDomain()Ljava/security/ProtectionDomain;")
                if self.version.fills_classes && !self.has_semerus_library() =>
            {
                const DOMAIN: &str = "Ljava/security/ProtectionDomain;";
                let mut code = self.native(&format!("java/lang/Class.getProtectionDomain0(){DOMAIN}"))?;
                let all = self.field_of(0xb2, "java/lang/Class$Holder", "allPermDomain", DOMAIN);
                let to = code.len() as u32;
                code.iter_mut().filter(|i| **i == ReturnValue).for_each(|i| *i = Goto(to));
                code.extend([Dup(1, 0), If(self::If::Ne, to + 4), Pop(1), all, ReturnValue]);
                code
            }
            ("java/lang/ClassLoader", "findBootstrapClass(Ljava/lang/String;)Ljava/lang/Class;") => {
                let hears = self.hearing();
                let mut code = Code::new(&[Local(0), hears, ClassForName, SetLocal(1), Local(1)]);
                code.add(&[If(self::If::Eq, label(0)), Const(0), Local(1), Modules(Told::Finds)]);
                code.add(&[If(self::If::Ne, label(0)), Const(0), SetLocal(1)]);
                code.mark(0).add(&[Local(1), ReturnValue]).end()
            }
            // The JVM finds the classes for the JDK's own loaders. Those that a program makes define theirs, which stops.
            // The JVM has the JDK's classes from the start: none is defined by a loader.
            ("jdk/internal/loader/BuiltinClassLoader", m) if m.starts_with("findClassInModuleOrNull(") => {
                let hears = self.hearing();
                let mut code = Code::new(&[Local(2), hears, ClassForName, SetLocal(3), Local(3)]);
                if self.has_module_path() {
                    // Not the JDK's: it is a module of the program's, and the JDK's code reads and defines it.
                    let define = "defineClass(Ljava/lang/String;Ljdk/internal/loader/BuiltinClassLoader$LoadedModule;)Ljava/lang/Class;";
                    let define = self.refer(call(SPECIAL, class, define));
                    code.add(&[If(self::If::Ne, label(0)), Local(0), Local(2), Local(1), define, SetLocal(3)]);
                    code.mark(0).add(&[Local(3)]);
                }
                code.add(&[ReturnValue]).end()
            }
            ("jdk/internal/loader/BuiltinClassLoader", "loadClassOrNull(Ljava/lang/String;Z)Ljava/lang/Class;")
                if !self.java_loads =>
            {
                let hears = self.hearing();
                let mut code = Code::new(&[Local(1), hears, ClassForName, SetLocal(3), Local(3)]);
                // An array's class isn't found so.
                code.add(&[If(self::If::Eq, label(0)), Local(3), IsArray, If(self::If::Ne, label(1))]);
                code.add(&[Local(0), Local(3), Modules(Told::Finds), If(self::If::Ne, label(0))]).mark(1);
                code.add(&[Const(0), SetLocal(3)]).mark(0).add(&[Local(3), ReturnValue]).end()
            }
            (
                "java/lang/Class",
                "getClassLoader0()Ljava/lang/ClassLoader;" | "getClassLoader()Ljava/lang/ClassLoader;",
            ) => {
                let app = "appClassLoader()Ljava/lang/ClassLoader;";
                let app = self.refer(call(STATICALLY, "jdk/internal/loader/ClassLoaders", app));
                let mut code = Code::new(&[Local(0), AboutClass(About::Loader), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), AboutClass(About::Loader), ReturnValue]).mark(0);
                code.add(&[Local(0), AboutClass(About::Program), If(self::If::Ne, label(1))]);
                code.add(&[Local(0), Modules(Told::LoaderOf), ReturnValue]);
                code.mark(1).add(&[app, ReturnValue]).end()
            }
            ("java/lang/reflect/Array", "multiNewArray(Ljava/lang/Class;[I)Ljava/lang/Object;") => self.nested_arrays(),
            ("java/lang/reflect/Array", "getLength(Ljava/lang/Object;)I") => {
                let null = Call(self.thrower("java/lang/NullPointerException", None));
                let text = "Argument is not an array".to_string();
                let not_one = Call(self.thrower("java/lang/IllegalArgumentException", Some(text)));
                let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), null]);
                code.mark(0).add(&[Local(0), ClassOf, IsArray, If(self::If::Ne, label(1)), not_one]);
                code.mark(1).add(&[Local(0), Length, ReturnValue]).end()
            }
            ("java/lang/reflect/Array", m) if m.starts_with("get") && m.contains(";I)") || m.starts_with("set") => {
                self.of_arrays(m)
            }
            ("java/lang/Class", "getModifiers()I") => vec![Local(0), Modifiers, ReturnValue],
            ("java/lang/Class", "getEnumConstantsShared()[Ljava/lang/Object;") => self.shared_enum_constants(),
            ("java/lang/Class", "getDeclaredFields0(Z)[Ljava/lang/reflect/Field;") => {
                vec![Local(0), CheckClass, Local(1), FieldsOf, ReturnValue]
            }
            ("java/lang/Class", "getDeclaredMethods0(Z)[Ljava/lang/reflect/Method;") => {
                vec![Local(0), CheckClass, Local(1), MethodsOf(false), ReturnValue]
            }
            ("java/lang/Class", "getDeclaredConstructors0(Z)[Ljava/lang/reflect/Constructor;") => {
                vec![Local(0), CheckClass, Local(1), MethodsOf(true), ReturnValue]
            }
            ("java/lang/Class", m) if about(m).is_some() => vec![Local(0), AboutClass(about(m)?), ReturnValue],
            ("jdk/internal/reflect/Reflection", "getClassAccessFlags(Ljava/lang/Class;)I") => {
                vec![Local(0), AboutClass(About::Flags), ReturnValue]
            }
            ("jdk/internal/reflect/Reflection", "areNestMates(Ljava/lang/Class;Ljava/lang/Class;)Z") => {
                vec![Local(0), Local(1), NestMates, ReturnValue]
            }
            // No array holds the values themselves.
            ("jdk/internal/value/ValueClass", "isFlatArray0([Ljava/lang/Object;)Z")
            | ("jdk/internal/value/ValueClass", "isNullRestrictedArray0([Ljava/lang/Object;)Z") => {
                vec![Const(0), ReturnValue]
            }
            ("jdk/internal/value/ValueClass", "newReferenceArray0(Ljava/lang/Class;I)[Ljava/lang/Object;") => {
                vec![Local(0), Local(1), ArrayOfClass, ReturnValue]
            }
            ("java/lang/Class", "isValue()Z") if self.has_values() => Self::says_is_value(),
            ("jdk/internal/value/ValueClass", "copyOfSpecialArray0([Ljava/lang/Object;II)[Ljava/lang/Object;") => {
                self.copy_of_some()
            }
            ("jdk/internal/value/ValueClass", "isAtomicArray0([Ljava/lang/Object;)Z") => vec![Const(1), ReturnValue],
            // It has a body, that asks for an annotation.
            ("jdk/internal/reflect/Reflection", "isCallerSensitive(Ljava/lang/reflect/Method;)Z") => {
                let of = "java/lang/reflect/Method";
                let (c, slot) = (self.get(of, "clazz", "Ljava/lang/Class;"), self.get(of, "slot", "I"));
                vec![Local(0), c, Local(0), slot, IsSensitive, ReturnValue]
            }
            (
                "jdk/internal/reflect/DirectMethodHandleAccessor$NativeAccessor"
                | "jdk/internal/reflect/NativeMethodAccessorImpl",
                "invoke0(Ljava/lang/reflect/Method;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;",
            ) => {
                let of = "java/lang/reflect/Method";
                let (c, slot) = (self.get(of, "clazz", "Ljava/lang/Class;"), self.get(of, "slot", "I"));
                vec![Local(1), Local(2), Local(0), c, Local(0), slot, Invoker, ReturnValue]
            }
            (
                "jdk/internal/reflect/DirectConstructorHandleAccessor$NativeAccessor"
                | "jdk/internal/reflect/NativeConstructorAccessorImpl",
                "newInstance0(Ljava/lang/reflect/Constructor;[Ljava/lang/Object;)Ljava/lang/Object;",
            ) => {
                let of = "java/lang/reflect/Constructor";
                let (c, slot) = (self.get(of, "clazz", "Ljava/lang/Class;"), self.get(of, "slot", "I"));
                vec![Const(0), Local(1), Local(0), c, Local(0), slot, Invoker, ReturnValue]
            }
            ("java/lang/reflect/Executable", "getParameters0()[Ljava/lang/reflect/Parameter;") => {
                self.of_executable(OfMember::Parameters)
            }
            ("java/lang/reflect/Executable", "getTypeAnnotationBytes0()[B") => {
                self.of_executable(OfMember::TypedMethod)
            }
            ("java/lang/reflect/Field", "getTypeAnnotationBytes0()[B") => {
                let mut code = vec![];
                for (name, d) in [("clazz", "Ljava/lang/Class;"), ("slot", "I"), ("modifiers", "I")] {
                    code.extend([Local(0), self.get(class, name, d)]);
                }
                code.extend([AboutMember(OfMember::TypedField), ReturnValue]);
                code
            }
            // What the bytes of annotations name, by its number in the class file.
            ("java/lang/Class", "getConstantPool()Ljdk/internal/reflect/ConstantPool;") => {
                let pool = "jdk/internal/reflect/ConstantPool";
                let of = self.put(pool, "constantPoolOop", "Ljava/lang/Object;");
                let init = self.refer(call(SPECIAL, pool, "<init>()V"));
                vec![self.refer(Ref::New(pool.into())), Dup(1, 0), init, Dup(1, 0), Local(0), of, ReturnValue]
            }
            ("jdk/internal/reflect/ConstantPool", m) => {
                let (one, two) = (vec![ReturnValue], vec![Const(0), ReturnWide]);
                let (back, asked) = match m.split_once('(')?.0 {
                    "getUTF8At0" => (one, PoolKind::Text),
                    "getIntAt0" => (one, PoolKind::Int),
                    "getFloatAt0" => (one, PoolKind::Float),
                    "getLongAt0" => (two, PoolKind::Long),
                    "getDoubleAt0" => (two, PoolKind::Double),
                    _ => return None,
                };
                // From 26 on it isn't given its own field any more.
                let of = match m.contains("(Ljava/lang/Object;") {
                    true => vec![Local(1), Local(2)],
                    false => vec![Local(0), self.get(class, "constantPoolOop", "Ljava/lang/Object;"), Local(1)],
                };
                [&of[..], &[ConstantAt(asked)], &back].concat()
            }
            ("java/lang/reflect/Array", "newArray(Ljava/lang/Class;I)Ljava/lang/Object;") => {
                let void = self.mirror_of("V");
                let not_one = Call(self.thrower("java/lang/IllegalArgumentException", None));
                let mut code = Code::new(&[Local(0), void, IfTwo(self::If::Ne, label(0)), not_one]);
                code.mark(0).add(&[Local(0), Local(1), ArrayOfClass, ReturnValue]).end()
            }
            ("jdk/internal/reflect/Reflection", "getCallerClass()Ljava/lang/Class;") => vec![CallerClass, ReturnValue],
            // 25's is Java code with a StackWalker, which leaves a lambda's class out.
            ("java/lang/SecurityManager", "getClassContext()[Ljava/lang/Class;")
                if self.version.has_a_security_manager =>
            {
                vec![ClassContext, ReturnValue]
            }
            (
                "java/security/AccessController",
                "getStackAccessControlContext()Ljava/security/AccessControlContext;",
            ) => vec![AccessContext, ReturnValue],
            (
                "java/security/AccessController",
                "getInheritedAccessControlContext()Ljava/security/AccessControlContext;",
            ) => {
                let of = ("inheritedAccessControlContext", "Ljava/security/AccessControlContext;");
                vec![CurrentCarrier, self.get("java/lang/Thread", of.0, of.1), ReturnValue]
            }
            (
                "java/security/AccessController",
                "getProtectionDomain(Ljava/lang/Class;)Ljava/security/ProtectionDomain;",
            ) => {
                let of = call(SPECIAL, "java/lang/Class", "getProtectionDomain0()Ljava/security/ProtectionDomain;");
                vec![Local(0), self.refer(of), ReturnValue]
            }
            ("java/security/AccessController", "ensureMaterializedForStackWalk(Ljava/lang/Object;)V") => vec![Return],
            // Bits: no archive of classes is in use or being made.
            ("jdk/internal/misc/CDS", "getCDSConfigStatus()I") => vec![Const(0), ReturnValue],
            ("java/io/ObjectStreamClass", "hasStaticInitializer(Ljava/lang/Class;)Z") => {
                // To ask for a method initializes the class.
                vec![Local(0), InitClass, Local(0), AboutClass(About::HasInitializer), ReturnValue]
            }
            ("java/io/ObjectStreamClass", "initNative()V") => vec![Return],
            // The archive of classes that HotSpot starts from isn't there.
            ("jdk/internal/misc/CDS", "isDumpingClassList0()Z" | "isDumpingArchive0()Z" | "isSharingEnabled0()Z") => {
                vec![Const(0), ReturnValue]
            }
            // The order of Set.of's and Map.of's elements comes from this. For 0 the JDK would take the time.
            ("jdk/internal/misc/CDS", "getRandomSeedForDumping()J") => {
                vec![ConstWide(self.salt.checked_add(1).unwrap_or(1) as i64), ReturnWide]
            }
            ("jdk/internal/misc/CDS", "initializeFromArchive(Ljava/lang/Class;)V") => vec![Return],
            _ => return None,
        })
    }

    /// The one array that the class keeps. Simple: the JDK calls `values` by reflection.
    fn shared_enum_constants(&mut self) -> Vec<Ins> {
        const ALL: &str = "[Ljava/lang/Object;";
        let vars = "java/lang/Class$EnumVars";
        let (holder, class, field, before) = match self.class_library {
            ClassLibrary::Semeru => {
                let its = self.refer(call(SPECIAL, "java/lang/Class", &format!("getEnumVars()L{vars};")));
                (vec![Local(0), its], vars, "cachedEnumConstants", Some(StoreFence(Stays::All)))
            }
            // It is volatile.
            ClassLibrary::OpenJdk | ClassLibrary::Android => (vec![Local(0)], "java/lang/Class", "enumConstants", None),
        };
        let mut code = Code::new(&holder);
        code.add(&[SetLocal(2), Local(2), self.get(class, field, ALL), SetLocal(1)]);
        code.add(&[Local(1), If(self::If::Ne, label(0)), Local(0), EnumConstants, SetLocal(1)]);
        code.add(&[Local(1), If(self::If::Eq, label(0))]).add(before.as_slice());
        code.add(&[Local(2), Local(1), self.put(class, field, ALL)]).mark(0).add(&[Local(1), ReturnValue]).end()
    }

    pub(crate) fn enum_constants(&mut self, c: u32) -> u32 {
        let class = self.classes[c as usize].name.to_string();
        let name = format!("the constants of {class}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let values = self.refer(call(STATICALLY, &class, &format!("values()[L{};", plain(&class))));
        self.made(&name, 0, 0, vec![values, ReturnValue])
    }

    /// The method that makes the Field objects of a class. A field's slot is its offset.
    pub(crate) fn fields_of(&mut self, c: u32, public: bool) -> u32 {
        if self.flavour == Flavour::Art {
            return self.art_fields(c, public);
        }
        const FIELD: &str = "java/lang/reflect/Field";
        let name = format!("the {}fields of {}", if public { "public " } else { "" }, self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let k = &self.classes[c as usize];
        let above = k.above.map_or(0, |a| self.classes[a as usize].fields.len());
        let mut all: Vec<_> = k.fields[above..].to_vec();
        all.extend(k.statics.iter().cloned());
        all.retain(|f| !public || f.flags & 1 != 0);
        // As they stand in the class file: nothing promises it, but it is what HotSpot does.
        let file = self.classes[c as usize].file.clone();
        let of_file = |f: &crate::jvm::Field| {
            let same = |m: &crate::jvm::classfile::Member| m.name == f.name && m.descriptor == f.descriptor;
            file.as_ref().and_then(|file| file.fields.iter().position(same))
        };
        // Without what the JVM added for itself.
        all.retain(|f| of_file(f).is_some());
        all.sort_by_key(of_file);
        let mirror = Const(self.mirror(c));
        let flagged = self.version.fields_have_flags;
        let mut code = vec![Const(all.len() as i64), self.refer(Ref::NewArray(format!("[L{FIELD};")))];
        for (at, f) in all.into_iter().enumerate() {
            let of = match f.descriptor.len() {
                1 => {
                    let p = self.class_by_descriptor(&f.descriptor).expect("a primitive one is always there");
                    Const(self.mirror(p))
                }
                _ => self.mirror_of(&self.types_seen(c, &f.descriptor)),
            };
            let (real, descriptor) = (f.name.clone(), f.descriptor.clone());
            let name = self.refer(Ref::Text(f.name));
            code.extend([Dup(1, 0), Const(at as i64), self.refer(Ref::New(FIELD.into())), Dup(1, 0), mirror, name, of]);
            let file = self.classes[c as usize].file.clone().expect("it has fields");
            // Those can't be set by reflection.
            let trusted = f.flags & 0x10 != 0 && (f.flags & 8 != 0 || file.record || file.hidden);
            code.extend([
                Const(f.flags as i64),
                // Two of the bits that 28's `Field` has for what the JVM knows: trusted, and that it can't hold null.
                Const(if flagged { (trusted as i64) << 4 | (f.never_null as i64) << 5 } else { trusted as i64 }),
                Const(f.at as i64),
            ]);
            let of_file = file.fields.iter().find(|m| m.name == real && m.descriptor == descriptor);
            let of_file = of_file.expect("from there");
            code.push(self.signature(&file, of_file.signature));
            code.extend(self.annotated(&of_file.annotations[0]));
            let trust = if flagged { 'I' } else { 'Z' };
            let init =
                format!("<init>(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;I{trust}ILjava/lang/String;[B)V");
            code.extend([self.refer(call(SPECIAL, FIELD, &init)), PutElement(Element::Reference)]);
        }
        code.push(ReturnValue);
        self.made(&name, 0, 0, code)
    }

    /// What the class file says of the method or constructor in local 0.
    fn of_executable(&mut self, what: OfMember) -> Vec<Ins> {
        const METHOD: &str = "java/lang/reflect/Method";
        let is_method = self.refer(Ref::InstanceOf(METHOD.into()));
        let mut code = Code::new(&[]);
        if what == OfMember::Parameters {
            code.add(&[Local(0)]);
        }
        code.add(&[Local(0), is_method, If(self::If::Eq, label(0))]);
        for (i, of) in [(0, METHOD), (1, "java/lang/reflect/Constructor")] {
            for (name, d) in [("clazz", "Ljava/lang/Class;"), ("slot", "I"), ("modifiers", "I")] {
                code.add(&[Local(0), self.get(of, name, d)]);
            }
            code.add(&[AboutMember(what), ReturnValue]);
            if i == 0 {
                code.mark(0);
            }
        }
        code.end()
    }
}
