package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import nz.rd.determino.interp.classes.ClassFile;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.ParameterNode;

/**
 * What a class's file says of the class beyond its code: annotations, generic signatures, members' parameters, nests.
 *
 * <p>Annotations are read by the JDK's own code, stepped, as in a JVM: it is given the attribute's bytes as they stand
 * in the class file, and asks for the constants those bytes name through a ConstantPool object of the class.
 */
final class ClassNatives {
    private ClassNatives() {}

    private static Klass klass(Object mirror) {
        return (Klass) ((Obj) mirror).vmData;
    }

    /** Where a class is from, as getProtectionDomain0 gives it: null for the JDK's own; for the program's, made by code of the machine's own. */
    private static Object domain(Machine vm, GuestThread t, Klass k) {
        if (k.isArray() || k.primitive || vm.source.isJdks(LoaderNatives.sourceName(vm, k))) {
            return null;
        }
        if (k.file != null) {
            throw vm.unmodelled("getProtectionDomain of a class that the program has defined (" + k.name + ")");
        }
        Klass files = vm.klass("nz/rd/determino/guest/ProgramFiles");
        if (!vm.ensureInit(t, files)) {
            return Natives.RETRY;
        }
        int directory = vm.source.resources(LoaderNatives.sourceName(vm, k) + ".class").keySet().stream().findFirst().orElse(0);
        Object[] where = {vm.string(t, vm.os.programDirectory(directory))};
        vm.invoke.push(t, files.methods.get("domain(Ljava/lang/String;)Ljava/security/ProtectionDomain;"), where, null);
        return Natives.CALLED;
    }

    /** The models that are there only for some JDKs, registered once the machine has its classes' source. */
    static void registerForJdk(Machine vm, BiConsumer<String, Natives.Model> reg) {
        if (vm.source.find("java/lang/Class").fields.stream().anyMatch(f -> f.name.equals("protectionDomain"))) {
            // Later JDKs (seen in 25) have no native for it: a JVM writes where a class is from into a field of the
            // Class when it defines it. So here the method itself has the model, with the answers of getProtectionDomain0.
            reg.accept("java/lang/Class.getProtectionDomain()Ljava/security/ProtectionDomain;", (t, a) -> {
                Object from = domain(vm, t, klass(a[0]));
                if (from != null) {
                    return from; // made at each call: a JVM gives the same one each time
                }
                Klass holder = vm.klass("java/lang/Class$Holder");
                return vm.ensureInit(t, holder) ? vm.getStatic(holder.name, "allPermDomain") : Natives.RETRY;
            });
        }
    }

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        reg.accept("nz/rd/determino/guest/Initializing.supers0(Ljava/lang/Class;)V", (t, a) -> vm.supersInitialized(t, klass(a[0])) ? null : Natives.RETRY);
        reg.accept("nz/rd/determino/guest/Initializing.keep0(Ljava/lang/Class;Ljava/lang/Throwable;)V", (t, a) -> {
            Klass failed = klass(a[0]);
            failed.failure = null;
            failed.failedWith = (Obj) a[1];
            return null;
        });
        String c = "java/lang/Class.";
        reg.accept(c + "getRawAnnotations()[B", (t, a) -> attribute(vm, t, klass(a[0]), ClassFile.CLASS, "RuntimeVisibleAnnotations"));
        reg.accept(c + "getRawTypeAnnotations()[B", (t, a) -> attribute(vm, t, klass(a[0]), ClassFile.CLASS, "RuntimeVisibleTypeAnnotations"));
        reg.accept(c + "getGenericSignature0()Ljava/lang/String;", (t, a) -> {
            Klass k = klass(a[0]);
            return k.node == null || k.node.signature == null ? null : vm.intern(k.node.signature);
        });
        reg.accept(c + "getConstantPool()Ljdk/internal/reflect/ConstantPool;", (t, a) -> {
            if (vm.file(klass(a[0])) == null) {
                return null;
            }
            Obj pool = vm.newObject(t, vm.klass("jdk/internal/reflect/ConstantPool"));
            vm.setField(pool, "constantPoolOop", a[0]);
            return pool;
        });
        // A primitive type has no file: a JVM answers with the latest version it reads (HotSpot's JVM_GetClassFileVersion).
        reg.accept(c + "getClassFileVersion0()I", (t, a) -> klass(a[0]).primitive ? 44 + vm.source.jdk() : vm.file(klass(a[0])) == null ? 0 : vm.file(klass(a[0])).version());
        reg.accept(c + "getClassAccessFlagsRaw0()I", (t, a) -> klass(a[0]).primitive ? 0x411 : vm.file(klass(a[0])) == null ? 0 : vm.file(klass(a[0])).access()); // public final abstract
        reg.accept(c + "getSigners()[Ljava/lang/Object;", (t, a) -> null);
        reg.accept(c + "getProtectionDomain0()Ljava/security/ProtectionDomain;", (t, a) -> domain(vm, t, klass(a[0])));
        reg.accept("java/security/AccessController.getProtectionDomain(Ljava/lang/Class;)Ljava/security/ProtectionDomain;", (t, a) -> null);
        reg.accept(c + "getDeclaredClasses0()[Ljava/lang/Class;", (t, a) -> {
            Klass k = klass(a[0]);
            List<Klass> members = new ArrayList<>();
            if (k.node != null) {
                for (InnerClassNode i : k.node.innerClasses) {
                    if (k.name.equals(i.outerName)) {
                        members.add(vm.klass(i.name));
                    }
                }
            }
            return mirrors(vm, t, members);
        });
        reg.accept(c + "getNestMembers0()[Ljava/lang/Class;", (t, a) -> {
            Klass host = nestHost(vm, klass(a[0]));
            List<Klass> members = new ArrayList<>(List.of(host));
            if (host.node != null && host.node.nestMembers != null) {
                host.node.nestMembers.forEach(m -> members.add(vm.klass(m)));
            }
            return mirrors(vm, t, members);
        });
        reg.accept(c + "getNestHost0()Ljava/lang/Class;", (t, a) -> vm.mirror(nestHost(vm, klass(a[0]))));
        reg.accept("jdk/internal/reflect/Reflection.areNestMates(Ljava/lang/Class;Ljava/lang/Class;)Z",
                (t, a) -> nestHost(vm, klass(a[0])) == nestHost(vm, klass(a[1])) ? 1 : 0);
        String executable = "java/lang/reflect/Executable.";
        reg.accept(executable + "getTypeAnnotationBytes0()[B", (t, a) -> {
            Klass.Method m = vm.invoke.member((Obj) a[0]).method;
            return attribute(vm, t, m.owner, ClassFile.member(m.name, m.desc), "RuntimeVisibleTypeAnnotations");
        });
        reg.accept("java/lang/reflect/Field.getTypeAnnotationBytes0()[B", (t, a) -> {
            Klass.Field f = vm.natives.fieldOf((Obj) a[0]);
            return attribute(vm, t, f.owner, ClassFile.member(f.name, f.desc), "RuntimeVisibleTypeAnnotations");
        });
        reg.accept(executable + "getParameters0()[Ljava/lang/reflect/Parameter;", (t, a) -> parameters(vm, t, (Obj) a[0]));
        constants(vm, reg);
        // Serialization asks these of a class; its reading and writing of fields goes by Unsafe.
        reg.accept("java/io/ObjectStreamClass.initNative()V", (t, a) -> null);
        reg.accept("java/io/ObjectStreamClass.hasStaticInitializer(Ljava/lang/Class;)Z", (t, a) -> klass(a[0]).methods.containsKey("<clinit>()V") ? 1 : 0);
    }

    /** The class's nest host: what its file names, if that class has it as a member; else itself (JVMS 5.4.4). */
    private static Klass nestHost(Machine vm, Klass k) {
        if (k.node == null || k.node.nestHostClass == null) {
            return k;
        }
        Klass host = vm.klass(k.node.nestHostClass);
        return host.node != null && host.node.nestMembers != null && host.node.nestMembers.contains(k.name) ? host : k;
    }

    /** The parameters' names and flags where the file has them (javac -parameters, a record's constructor), else null: the JDK then names them arg0, arg1. */
    private static Arr parameters(Machine vm, GuestThread t, Obj executable) {
        List<ParameterNode> all = vm.invoke.member(executable).method.node.parameters;
        if (all == null) {
            return null;
        }
        Klass k = vm.klass("java/lang/reflect/Parameter");
        Arr out = vm.newArray(t, vm.arrayOf(k), all.size());
        for (int i = 0; i < out.length; i++) {
            Obj p = vm.newObject(t, k);
            vm.setField(p, "name", all.get(i).name == null ? null : vm.intern(all.get(i).name));
            vm.setField(p, "modifiers", all.get(i).access);
            vm.setField(p, "executable", executable);
            vm.setField(p, "index", i);
            out.poke(i, p);
        }
        return out;
    }

    /** Fills in what a RecordComponent object has of its component's attributes. */
    static void ofComponent(Machine vm, GuestThread t, Obj reflected, Klass owner, String name) {
        String component = ClassFile.component(name);
        signatureAndAnnotations(vm, t, reflected, owner, component);
        vm.setField(reflected, "typeAnnotations", attribute(vm, t, owner, component, "RuntimeVisibleTypeAnnotations"));
        List<Klass.Method> methods = List.copyOf(owner.methods.values());
        for (int i = 0; i < methods.size(); i++) {
            if (methods.get(i).name.equals(name) && methods.get(i).args.length == 0) {
                vm.setField(reflected, "accessor", MoreNatives.reflected(vm, t, vm.mirror(owner), methods.get(i), i));
            }
        }
    }

    private static void signatureAndAnnotations(Machine vm, GuestThread t, Obj reflected, Klass owner, String of) {
        ClassFile file = vm.file(owner);
        byte[] signature = file.attribute(of, "Signature");
        if (signature != null) {
            vm.setField(reflected, "signature", vm.intern(file.utf8At((signature[0] & 0xff) << 8 | signature[1] & 0xff)));
        }
        vm.setField(reflected, "annotations", attribute(vm, t, owner, of, "RuntimeVisibleAnnotations"));
    }

    /** Fills in what a Field, Method or Constructor object has of its member's attributes. */
    static void ofMember(Machine vm, GuestThread t, Obj reflected, Klass owner, String name, String desc) {
        ClassFile file = vm.file(owner);
        if (file == null) {
            return;
        }
        String member = ClassFile.member(name, desc);
        signatureAndAnnotations(vm, t, reflected, owner, member);
        if (!reflected.klass.name.equals("java/lang/reflect/Field")) {
            vm.setField(reflected, "parameterAnnotations", attribute(vm, t, owner, member, "RuntimeVisibleParameterAnnotations"));
        }
        if (reflected.klass.name.equals("java/lang/reflect/Method")) {
            vm.setField(reflected, "annotationDefault", attribute(vm, t, owner, member, "AnnotationDefault"));
        }
    }

    private static Arr attribute(Machine vm, GuestThread t, Klass k, String of, String name) {
        ClassFile file = vm.file(k);
        byte[] b = file == null ? null : file.attribute(of, name);
        if (b == null) {
            return null;
        }
        return bytes(vm, t, b);
    }

    static Arr bytes(Machine vm, GuestThread t, byte[] b) {
        Arr out = vm.newArray(t, vm.klass("[B"), b.length);
        System.arraycopy(b, 0, out.data, 0, b.length);
        return out;
    }

    private static Arr mirrors(Machine vm, GuestThread t, List<Klass> all) {
        Arr out = vm.newArray(t, vm.klass("[Ljava/lang/Class;"), all.size());
        for (int i = 0; i < out.length; i++) {
            out.poke(i, vm.mirror(all.get(i)));
        }
        return out;
    }

    private interface Constant {
        Object of(ClassFile file, int index);
    }

    /** jdk.internal.reflect.ConstantPool: the constants of a class file by their numbers. Those of members are not here: no annotation has any. */
    private static void constants(Machine vm, BiConsumer<String, Natives.Model> reg) {
        constant(vm, reg, "getIntAt0", "I", ClassFile::intAt);
        constant(vm, reg, "getLongAt0", "J", ClassFile::longAt);
        constant(vm, reg, "getFloatAt0", "F", (f, i) -> Float.intBitsToFloat(f.intAt(i)));
        constant(vm, reg, "getDoubleAt0", "D", (f, i) -> Double.longBitsToDouble(f.longAt(i)));
        constant(vm, reg, "getUTF8At0", "Ljava/lang/String;", (f, i) -> vm.intern(f.utf8At(i)));
        constant(vm, reg, "getStringAt0", "Ljava/lang/String;", (f, i) -> vm.intern(f.nameAt(i)));
        constant(vm, reg, "getClassAt0", "Ljava/lang/Class;", (f, i) -> vm.mirror(vm.klass(f.nameAt(i))));
        constant(vm, reg, "getTagAt0", "B", ClassFile::tag);
        reg.accept("jdk/internal/reflect/ConstantPool.getSize0(Ljava/lang/Object;)I", (t, a) -> vm.file(klass(a[1])).constants());
    }

    private static void constant(Machine vm, BiConsumer<String, Natives.Model> reg, String name, String type, Constant c) {
        reg.accept("jdk/internal/reflect/ConstantPool." + name + "(Ljava/lang/Object;I)" + type, (t, a) -> {
            ClassFile file = vm.file(klass(a[1]));
            int index = (Integer) a[2];
            if (index <= 0 || index >= file.constants()) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", "Constant pool index out of bounds");
                return null;
            }
            return c.of(file, index);
        });
    }
}
