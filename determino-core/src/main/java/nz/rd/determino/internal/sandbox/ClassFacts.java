package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import nz.rd.determino.internal.jdk.JdkMonitors;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * What the rewriter knows about classes other than the one it is rewriting: a class's fields, superclass and access
 * flags, read from its class file (never by loading it), and what the JDK's own classes are (thread, class loader,
 * throwable, final, locking), asked of the platform class loader. Answers are kept for the life of the
 * {@link Program}, since the same classes are asked about again and again.
 */
final class ClassFacts {
    private final Program program;
    /** How class files are read: with the surrogate JDK classes renamed, as they are rewritten. */
    private final SurrogateNames surrogateNames;

    /** Class name to (field name to access flags), and to its superclass: read from class files, never by loading. */
    private final Map<String, Map<String, Integer>> fields = new HashMap<>();

    private final Map<String, String> supers = new HashMap<>();

    /** Class name to its methods (name + descriptor) and to its superinterfaces, read with its fields. */
    private final Map<String, Set<String>> methods = new HashMap<>();

    private final Map<String, List<String>> interfaces = new HashMap<>();

    ClassFacts(Program program, SurrogateNames surrogateNames) {
        this.program = program;
        this.surrogateNames = surrogateNames;
    }

    /** A class's superclass, as its class file names it, once its fields have been read ({@link #fieldsOf}); else null. */
    String superName(String internalName) {
        return supers.get(internalName);
    }

    /**
     * Runs {@code body} knowing a class defined at run time ({@code cn}, read without its code) by its own fields,
     * superclass and access flags, not by a class file of its name; what was known of that name before is known again
     * afterwards.
     */
    <T> T whileDefining(ClassNode cn, Supplier<T> body) {
        Map<String, Integer> declared = new HashMap<>();
        for (FieldNode f : cn.fields) {
            declared.put(f.name, f.access);
        }
        Map<String, Integer> fieldsBefore = fields.put(cn.name, declared);
        String superBefore = supers.put(cn.name, cn.superName);
        Set<String> methodsBefore = methods.put(cn.name, methodsOf(cn));
        List<String> interfacesBefore = interfaces.put(cn.name, cn.interfaces);
        Integer accessBefore = classAccess.put(cn.name, cn.access);
        try {
            return body.get();
        } finally {
            restore(fields, cn.name, fieldsBefore);
            restore(supers, cn.name, superBefore);
            restore(methods, cn.name, methodsBefore);
            restore(interfaces, cn.name, interfacesBefore);
            restore(classAccess, cn.name, accessBefore);
        }
    }

    /**
     * Whether a class would have the JVM's identity hash: it declares no {@code hashCode()}, and its superclass is
     * the JDK's (a rewritten one has its own override) and doesn't either, nor makes it final.
     */
    boolean inheritsIdentityHash(ClassNode cn) {
        if ((cn.access & Opcodes.ACC_INTERFACE) != 0
                || cn.superName == null
                || isGuest(cn.superName)
                || cn.superName.startsWith(Program.SURROGATE)) {
            return false;
        }
        for (MethodNode m : cn.methods) {
            if (m.name.equals("hashCode") && m.desc.equals("()I")) {
                return false;
            }
        }
        return objectsHashCode(cn.superName);
    }

    /** Whether a JDK class (by internal name) has Object's {@code hashCode()}: the JVM's identity hash. */
    static boolean objectsHashCode(String jdkClass) {
        try {
            Method h = Class.forName(jdkClass.replace('/', '.'), false, ClassLoader.getPlatformClassLoader())
                    .getMethod("hashCode");
            return h.getDeclaringClass() == Object.class;
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
            return false;
        }
    }

    private final Map<String, Boolean> accessible = new HashMap<>();

    /** A guest or surrogate class's access flags, from its class file (null if there is none). */
    private final Map<String, Integer> classAccess = new HashMap<>();

    Integer classAccess(String internalName) {
        return classAccess.computeIfAbsent(internalName, n -> {
            try {
                byte[] bytes = program.classFile(n);
                return bytes == null ? null : new ClassReader(bytes).getAccess();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    boolean isInterface(String internalName) {
        Integer access = classAccess(internalName);
        return access != null && (access & Opcodes.ACC_INTERFACE) != 0;
    }

    /**
     * A module like the run's: a class loader's unnamed module is its own, not its parent's, and the run's classes
     * (guests and copies) are defined by loaders under determino's. The host agent exports {@code jdk.internal.misc} to
     * determino's own module, which the run's never have: asked of determino's module, a copy's access to that
     * package would look allowed, and the copy would fail to link (JDK 25's {@code DualPivotQuicksort} reads
     * {@code Unsafe.ARRAY_INT_BASE_OFFSET}: IllegalAccessError in {@code Arrays.parallelSort}).
     */
    private static final Module RUN_MODULE =
            new java.net.URLClassLoader(new java.net.URL[0], ClassFacts.class.getClassLoader()).getUnnamedModule();

    /** Whether a class can be named from the run's unnamed modules: guest, surrogate, or public in an exported package. */
    boolean typeAccessible(String internalName) {
        if (internalName.startsWith(Program.SURROGATE) || isGuest(internalName)) {
            return true;
        }
        return accessible.computeIfAbsent(internalName, n -> {
            try {
                Class<?> c = Class.forName(n.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
                return Modifier.isPublic(c.getModifiers()) && c.getModule().isExported(c.getPackageName(), RUN_MODULE);
            } catch (ClassNotFoundException | LinkageError e) {
                return true;
            }
        });
    }

    /**
     * Whether a class (by internal name) is the program's, which the sandbox defines and rewrites: anything but the
     * JDK's, determino's own (but for its guest-side classes), ASM's, and arrays. A surrogate, named under
     * {@link Program#SURROGATE}, counts as the program's.
     */
    static boolean isGuest(String internalName) {
        return !(internalName.startsWith("java/")
                || internalName.startsWith("jdk/")
                || internalName.startsWith("sun/")
                || internalName.startsWith("org/objectweb/asm/")
                || internalName.startsWith("nz/rd/determino/")
                        && !internalName.startsWith("nz/rd/determino/internal/guest/")
                || internalName.startsWith("[")
                || SHARED_PREFIXES.stream().anyMatch(internalName::startsWith)
                        && OTHER_JDK_PACKAGES.contains(packageOf(internalName)));
    }

    /** Where the JDK's own packages and libraries' share a name's start: {@code javax.inject}, {@code com.sun.istack}. */
    private static final List<String> SHARED_PREFIXES = List.of("javax/", "com/sun/", "org/", "netscape/");

    /**
     * The packages of the JDK's own modules whose names don't say so: java.xml's {@code org.xml.sax}, {@code org.w3c.dom}
     * and {@code javax.xml.parsers}, java.security.jgss's {@code org.ietf.jgss}... (internal names, with a trailing
     * slash). Their classes are the JDK's: a copy defined inside (from the JDK, or from a jar such as xml-apis that
     * bundles them) would be a second {@code XMLReader}, which the JDK's own {@code SAXParser} can't hand to the guest.
     */
    private static final Set<String> OTHER_JDK_PACKAGES = ModuleLayer.boot().modules().stream()
            .filter(m -> m.getName().startsWith("java.") || m.getName().startsWith("jdk."))
            .flatMap(m -> m.getPackages().stream())
            .map(p -> p.replace('.', '/') + "/")
            .filter(p -> SHARED_PREFIXES.stream().anyMatch(p::startsWith))
            .collect(Collectors.toUnmodifiableSet());

    static String packageOf(String internalName) {
        return internalName.substring(0, internalName.lastIndexOf('/') + 1);
    }

    private static <V> void restore(Map<String, V> map, String key, V before) {
        if (before == null) {
            map.remove(key);
        } else {
            map.put(key, before);
        }
    }

    /** Whether a class (by internal name) is a class loader: the JDK's, or the program's own subclass of one. */
    boolean isClassLoader(String internalName) {
        String c = internalName;
        while (c != null && isGuest(c) && !c.startsWith(Program.SURROGATE)) {
            fieldsOf(c); // Reads its superclass too.
            c = supers.get(c);
        }
        if (c == null) {
            return false;
        }
        try {
            return ClassLoader.class.isAssignableFrom(
                    Class.forName(c.replace('/', '.'), false, ClassLoader.getPlatformClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private final Map<String, Boolean> jdkThrowables = new ConcurrentHashMap<>();

    /**
     * Whether a JDK class is a {@code Throwable}: making one (a retry loop's "not yet" exception) records a stack
     * trace and a message, and moves nothing on that a loop could be waiting for.
     */
    boolean isJdkThrowable(String internalName) {
        return internalName.startsWith("java/")
                && jdkThrowables.computeIfAbsent(internalName, n -> {
                    try {
                        return Throwable.class.isAssignableFrom(
                                Class.forName(n.replace('/', '.'), false, ClassLoader.getPlatformClassLoader()));
                    } catch (ClassNotFoundException | LinkageError e) {
                        return false;
                    }
                });
    }

    Map<String, Integer> fieldsOf(String internalName) {
        return fields.computeIfAbsent(internalName, n -> {
            Map<String, Integer> declared = new HashMap<>();
            try {
                byte[] bytes = program.classFile(n);
                if (bytes != null) {
                    // Straight from the reader, remapping only what is kept: the superclass, the interfaces and the
                    // methods' descriptors (names are never remapped). No tree, no signatures or annotations.
                    Set<String> declaredMethods = new HashSet<>();
                    new ClassReader(bytes)
                            .accept(
                                    new org.objectweb.asm.ClassVisitor(Opcodes.ASM9) {
                                        @Override
                                        public void visit(
                                                int version,
                                                int access,
                                                String name,
                                                String signature,
                                                String superName,
                                                String[] superInterfaces) {
                                            supers.put(n, superName == null ? null : surrogateNames.mapType(superName));
                                            List<String> mapped = new ArrayList<>();
                                            if (superInterfaces != null) {
                                                for (String i : superInterfaces) {
                                                    mapped.add(surrogateNames.mapType(i));
                                                }
                                            }
                                            interfaces.put(n, mapped);
                                        }

                                        @Override
                                        public org.objectweb.asm.FieldVisitor visitField(
                                                int access,
                                                String name,
                                                String descriptor,
                                                String signature,
                                                Object value) {
                                            declared.put(name, access);
                                            return null;
                                        }

                                        @Override
                                        public org.objectweb.asm.MethodVisitor visitMethod(
                                                int access,
                                                String name,
                                                String descriptor,
                                                String signature,
                                                String[] exceptions) {
                                            if (isFinalizer(name, descriptor, access)) {
                                                finalizers.add(n);
                                            }
                                            declaredMethods.add(name + surrogateNames.mapMethodDesc(descriptor));
                                            return null;
                                        }
                                    },
                                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    methods.put(n, declaredMethods);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return declared;
        });
    }

    private final Map<String, Boolean> letsThisOut = new HashMap<>();

    /**
     * Whether a constructor of a class or of its superclasses may let {@code this} out before it is done, so that another
     * thread may have the object before its final fields are written: whether one does anything with it but reach its fields
     * and call the constructor it begins with. A JDK class's own constructors are taken not to. True if there's no telling.
     */
    boolean letsThisOut(String internalName) {
        for (String c = internalName; c != null && isGuest(c); c = supers.get(c)) {
            Boolean out = letsThisOut.get(c);
            if (out == null) {
                try {
                    byte[] bytes = program.classFile(c);
                    if (bytes == null) {
                        return true; // Made at run time: not remembered, as another may have its name.
                    }
                    out = letsThisOut(bytes);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                letsThisOut.put(c, out);
            }
            if (out) {
                return true;
            }
            fieldsOf(c); // Reads its superclass too.
        }
        return false;
    }

    private static boolean letsThisOut(byte[] bytes) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        for (MethodNode m : cn.methods) {
            if (m.name.equals("<init>") && letsThisOut(cn.name, m)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a constructor uses {@code this} for more than its fields and the constructor it calls. */
    private static boolean letsThisOut(String owner, MethodNode init) {
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new Copies()).analyze(owner, init);
        } catch (AnalyzerException e) {
            return true;
        }
        for (int i = 0; i < frames.length; i++) {
            AbstractInsnNode in = init.instructions.get(i);
            Frame<SourceValue> f = frames[i];
            if (f == null || in.getOpcode() < 0) {
                continue;
            }
            // What it takes off the stack that is fine for this to be: a field's object, a constructor's.
            int below =
                    switch (in.getOpcode()) {
                        case Opcodes.GETFIELD -> 1;
                        case Opcodes.PUTFIELD -> 2;
                        case Opcodes.INVOKESPECIAL -> ((MethodInsnNode) in).name.equals("<init>")
                                ? Type.getArgumentCount(((MethodInsnNode) in).desc) + 1
                                : 0;
                        default -> 0;
                    };
            int takes = takes(in, f);
            for (int k = 1; k <= takes; k++) {
                if (k != below && isThis(f.getStack(f.getStackSize() - k))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** A copy of a value comes from where the value did. */
    private static final class Copies extends SourceInterpreter {
        Copies() {
            super(Opcodes.ASM9);
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode in, SourceValue value) {
            return in.getOpcode() == Opcodes.ALOAD && ((VarInsnNode) in).var == 0
                    ? super.copyOperation(in, value)
                    : value;
        }
    }

    private static boolean isThis(SourceValue v) {
        for (AbstractInsnNode from : v.insns) {
            if (from instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == 0) {
                return true;
            }
        }
        return false;
    }

    /** How many values an instruction takes off the stack, of those that may let one out. */
    private static int takes(AbstractInsnNode in, Frame<SourceValue> f) {
        int n =
                switch (in) {
                    case FieldInsnNode x -> x.getOpcode() == Opcodes.PUTFIELD
                            ? 2
                            : x.getOpcode() == Opcodes.GETSTATIC ? 0 : 1;
                    case MethodInsnNode x -> Type.getArgumentCount(x.desc)
                            + (x.getOpcode() == Opcodes.INVOKESTATIC ? 0 : 1);
                    case InvokeDynamicInsnNode x -> Type.getArgumentCount(x.desc);
                    default -> switch (in.getOpcode()) {
                        case Opcodes.ARETURN, Opcodes.ATHROW, Opcodes.CHECKCAST, Opcodes.AASTORE -> 1;
                        default -> 0; // Copies it (what is done with the copy says), compares it, or can't have it.
                    };
                };
        return Math.min(n, f.getStackSize());
    }

    private static Set<String> methodsOf(ClassNode cn) {
        Set<String> out = new HashSet<>();
        for (MethodNode m : cn.methods) {
            out.add(m.name + m.desc);
        }
        return out;
    }

    /**
     * The class that declares a static used through {@code owner} ({@code GETSTATIC}, {@code PUTSTATIC} or {@code
     * INVOKESTATIC}; {@code member} is a field's name, or a method's name and descriptor), as the JVM resolves it (JVMS
     * 5.4.3.2, 5.4.3.3): {@code owner} if it declares it, else for a field its superinterfaces and then its superclass,
     * for a method its superclass. The first JDK class on the way stands for itself and those above it; {@code owner}
     * if a class file is missing.
     */
    String declaring(String owner, String member, boolean field) {
        String found = declaringIn(owner, member, field);
        return found == null ? owner : found;
    }

    private String declaringIn(String c, String member, boolean field) {
        if (c == null || !isGuest(c)) {
            return c;
        }
        Map<String, Integer> declared = fieldsOf(c); // Reads its methods, superclass and superinterfaces too.
        if (field
                ? declared.containsKey(member)
                : methods.getOrDefault(c, Set.of()).contains(member)) {
            return c;
        }
        String inInterface = field ? interfaceDeclaring(c, member) : null;
        return inInterface != null ? inInterface : declaringIn(supers.get(c), member, field);
    }

    /**
     * The interface that declares {@code method} (its name and descriptor), of those {@code c} and its superclasses inside
     * have, the nearest first; null if there is none, or if one of those classes, or {@code c}, declares it itself.
     */
    String interfaceWith(String c, String method) {
        for (String k = c; k != null && isGuest(k); k = supers.get(k)) {
            fieldsOf(k);
            if (methods.getOrDefault(k, Set.of()).contains(method)) {
                return null;
            }
        }
        for (String k = c; k != null && isGuest(k); k = supers.get(k)) {
            String found = superinterfaceWith(k, method);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private String superinterfaceWith(String c, String method) {
        for (String i : interfaces.getOrDefault(c, List.of())) {
            if (isGuest(i)) {
                fieldsOf(i);
                String found = methods.getOrDefault(i, Set.of()).contains(method) ? i : superinterfaceWith(i, method);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** The program's class's (or interface's) direct superinterfaces, as its class file names them. */
    List<String> interfaces(String internalName) {
        fieldsOf(internalName);
        return interfaces.getOrDefault(internalName, List.of());
    }

    /**
     * Whether a method ({@code method}, its name and descriptor) called through a program's class or interface is
     * declared by none of its classes and interfaces inside: one it inherits from a class or interface outside. No,
     * if a class file on the way is missing.
     */
    boolean inheritedFromOutside(String owner, String method) {
        return isGuest(owner) && !method.startsWith("<") && !declaredInside(owner, method, new HashSet<>());
    }

    /**
     * Whether a class or interface is inside and declares {@code method} (its name and descriptor) or inherits it from
     * one inside.
     */
    boolean declaresOrInherits(String type, String method) {
        return declaredInside(type, method, new HashSet<>());
    }

    /** Whether a class or interface of the program's extends one of the JDK's, or a copy of one, other than Object. */
    boolean extendsTheJdk(String internalName) {
        String c = internalName;
        while (c != null && isGuest(c) && !c.startsWith(Program.SURROGATE)) {
            if (!interfaces(c).stream().allMatch(i -> isGuest(i) && !i.startsWith(Program.SURROGATE))) {
                return true;
            }
            c = superName(c);
        }
        return c != null && !c.equals("java/lang/Object");
    }

    /** As {@link #inheritedFromOutside}, but one it inherits from the run's copy of a JDK class or interface counts too. */
    boolean inheritedFromTheJdk(String owner, String method) {
        return isGuest(owner)
                && !owner.startsWith(Program.SURROGATE)
                && !method.startsWith("<")
                && !declared(owner, method, false, new HashSet<>());
    }

    private boolean declaredInside(String c, String method, Set<String> seen) {
        return declared(c, method, true, seen);
    }

    /** {@link #declaresOrInherits}; {@code copies}: a copy of a JDK class counts as inside. */
    private boolean declared(String c, String method, boolean copies, Set<String> seen) {
        if (c == null || !isGuest(c) || !copies && c.startsWith(Program.SURROGATE) || !seen.add(c)) {
            return false;
        }
        if (classAccess(c) == null) {
            return true;
        }
        fieldsOf(c);
        if (methods.getOrDefault(c, Set.of()).contains(method) || declared(supers.get(c), method, copies, seen)) {
            return true;
        }
        for (String i : interfaces.getOrDefault(c, List.of())) {
            if (declared(i, method, copies, seen)) {
                return true;
            }
        }
        return false;
    }

    /** The program's superinterface of {@code c}, or of one of them, that declares {@code field}; else null. */
    private String interfaceDeclaring(String c, String field) {
        for (String i : interfaces.getOrDefault(c, List.of())) {
            if (isGuest(i)) {
                String found = fieldsOf(i).containsKey(field) ? i : interfaceDeclaring(i, field);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private final Set<String> finalizers = ConcurrentHashMap.newKeySet();

    static boolean isFinalizer(MethodNode m) {
        return isFinalizer(m.name, m.desc, m.access);
    }

    static boolean isFinalizer(String name, String desc, int access) {
        return name.equals("finalize")
                && desc.equals("()V")
                && (access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC)) == 0;
    }

    /** Whether {@code finalize()} called on this class resolves to one of the program's own (renamed), not the JDK's. */
    boolean finalizesItself(String internalName) {
        for (String c = internalName; c != null && isGuest(c); c = supers.get(c)) {
            fieldsOf(c);
            if (finalizers.contains(c)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a class is {@code type} or a guest subclass of it. */
    boolean isA(String internalName, String type) {
        for (String c = internalName; c != null; c = supers.get(c)) {
            if (c.equals(type)) {
                return true;
            }
            if (!isGuest(c)) {
                return false;
            }
            fieldsOf(c); // Reads its superclass too.
        }
        return false;
    }

    boolean isThread(String internalName) {
        for (String c = internalName; c != null; c = supers.get(c)) {
            if (c.equals("java/lang/Thread")) {
                return true;
            }
            if (!isGuest(c)) {
                return false;
            }
            fieldsOf(c); // Reads its superclass too.
        }
        return false;
    }

    /**
     * Whether a class is {@code java/lang/Throwable} or a subclass of it: a JDK exception the program catches
     * ({@code NumberFormatException}), or a library's or the program's own.
     */
    boolean isThrowable(String internalName) {
        for (String c = internalName; c != null; c = supers.get(c)) {
            if (c.equals("java/lang/Throwable")) {
                return true;
            }
            if (!isGuest(c)) {
                // Not the run's: the host's class, asked without running anything of it.
                try {
                    return Throwable.class.isAssignableFrom(
                            Class.forName(c.replace('/', '.'), false, ClassFacts.class.getClassLoader()));
                } catch (ClassNotFoundException | LinkageError e) {
                    return false;
                }
            }
            fieldsOf(c); // Reads its superclass too.
        }
        return false;
    }

    private final Map<String, Boolean> unreachable = new ConcurrentHashMap<>();

    /**
     * Whether a method of a JDK class left outside is one a copy of its caller can no longer call: not public, or in a
     * class only its own package can name ({@code java.lang.StringLatin1}).
     */
    boolean unreachable(MethodInsnNode call) {
        if (call.name.startsWith("<") || call.owner.startsWith("jdk/internal/") || call.owner.startsWith("sun/")) {
            return false; // Constructors, and the internals, which have their own cases.
        }
        return unreachable.computeIfAbsent(call.owner + "." + call.name + call.desc, k -> {
            if (!typeAccessible(call.owner)) {
                return true;
            }
            try {
                for (Class<?> c = Class.forName(
                                call.owner.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
                        c != null;
                        c = c.getSuperclass()) {
                    for (Method method : c.getDeclaredMethods()) {
                        if (method.getName().equals(call.name)
                                && Type.getMethodDescriptor(method).equals(call.desc)) {
                            int mod = method.getModifiers();
                            return !Modifier.isPublic(mod) && !Modifier.isProtected(mod) && !Modifier.isPrivate(mod);
                        }
                    }
                }
            } catch (ClassNotFoundException | LinkageError e) {
                // Not the JDK's after all, or not loadable here: leave the call as it is.
            }
            return false;
        });
    }

    /**
     * Whether a constructor of a public JDK class left outside is one a copy of its caller can no longer call: its own
     * package's, or protected (JDK 25's {@code CompletableFuture} making a {@code CancellationException} with a cause).
     */
    boolean unreachableConstructor(MethodInsnNode init) {
        if (init.owner.startsWith(Program.SURROGATE) || isGuest(init.owner) || init.owner.startsWith("[")) {
            return false;
        }
        return unreachable.computeIfAbsent(init.owner + "." + init.name + init.desc, k -> {
            try {
                Class<?> c =
                        Class.forName(init.owner.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
                for (Constructor<?> constructor : c.getDeclaredConstructors()) {
                    if (Type.getConstructorDescriptor(constructor).equals(init.desc)) {
                        int mod = constructor.getModifiers();
                        return !Modifier.isPublic(mod) && !Modifier.isPrivate(mod);
                    }
                }
            } catch (ClassNotFoundException | LinkageError e) {
                // Not the JDK's after all, or not loadable here: leave the call as it is.
            }
            return false;
        });
    }

    private final Map<String, Boolean> locking = new HashMap<>();

    /** Whether a JDK class's methods take a real monitor ({@code JdkMonitors}). */
    boolean locksMonitor(String internalName) {
        return locking.computeIfAbsent(internalName, n -> {
            try {
                Class<?> c = Class.forName(n.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
                return !JdkMonitors.of(c).none();
            } catch (ClassNotFoundException | LinkageError e) {
                return false;
            }
        });
    }

    /** Whether the JDK's class takes its real monitor for {@code method} (its name and descriptor). */
    boolean locksMonitor(String internalName, String method) {
        if (!locksMonitor(internalName)) {
            return false;
        }
        try {
            Class<?> c = Class.forName(internalName.replace('/', '.'), false, ClassLoader.getPlatformClassLoader());
            return JdkMonitors.of(c).methods().contains(method.replace("L" + Program.SURROGATE, "L"));
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private final Map<String, Boolean> finalJdk = new HashMap<>();

    /** Whether a JDK class is final (so a call on it runs its own code, and the class alone says what that is). */
    boolean finalJdkClass(String internalName) {
        return finalJdk.computeIfAbsent(internalName, n -> {
            try {
                return Modifier.isFinal(Class.forName(n.replace('/', '.'), false, ClassLoader.getPlatformClassLoader())
                        .getModifiers());
            } catch (ClassNotFoundException | LinkageError e) {
                return false;
            }
        });
    }
}
