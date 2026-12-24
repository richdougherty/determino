package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Hooks for the program's classes: their initialisation, as the run models it ({@link ClassInit}); finding one by
 * name, where a JDK class the run copies is its copy; and classes the program defines at run time, rewritten like those
 * it loads.
 */
public final class ClassesRt {
    private ClassesRt() {}

    /** {@code MethodType.fromMethodDescriptorString}: where the descriptor names a class the run copies, its copy. */
    @InsteadOf("java.lang.invoke.MethodType.fromMethodDescriptorString")
    public static java.lang.invoke.MethodType methodType(String descriptor, ClassLoader loader)
            throws ClassNotFoundException {
        java.lang.invoke.MethodType type =
                java.lang.invoke.MethodType.fromMethodDescriptorString(descriptor, loader);
        Ctx c = Engine.current();
        if (c == null) {
            return type;
        }
        Program.Loader run = Program.runsLoader(loader);
        ClassLoader copies = run != null ? run : Machine.of(c).world.nodes.node(c).loader;
        type = type.changeReturnType(copyOf(type.returnType(), copies));
        for (int i = 0; i < type.parameterCount(); i++) {
            type = type.changeParameterType(i, copyOf(type.parameterType(i), copies));
        }
        return type;
    }

    private static Class<?> copyOf(Class<?> named, ClassLoader copies) throws ClassNotFoundException {
        String loaded = named.isPrimitive() ? named.getName() : loadName(named.getName());
        return loaded.equals(named.getName()) ? named : Class.forName(loaded, false, copies);
    }

    /** Before an active use of a class of the program's: its initialisation, as the run models it ({@code Machine.initialise}). */
    public static void initialise(Class<?> c) {
        Ctx ctx = Engine.current();
        if (ctx != null) {
            Machine.of(ctx).classInit.initialise(ctx, c);
        } else if (Program.loaderOf(c) instanceof Program.Loader l
                && (l.machine == null ? ClassInit.hasInitialiser(c) : !l.machine.classInit.initialised(c))) {
            ctx(); // Outside the run, only a class with nothing left to initialise can be used.
        }
    }

    /**
     * As {@link #initialise}, before a constructor or static method is called by reflection: where its initialiser fails,
     * the caller gets that error itself. From within the call it would get an {@code InvocationTargetException} with it.
     */
    static void initialiseReflected(Class<?> c) {
        if (Engine.current() != null && !c.isInterface() && !java.lang.reflect.Modifier.isAbstract(c.getModifiers())) {
            initialise(c);
        }
    }

    /** As {@link #initialise}, of the superclass of {@code c} with this name, which the code that uses it can't name. */
    public static void initialiseDeclaring(Class<?> c, String name) {
        Class<?> declaring = c;
        while (declaring != null && !Program.definedName(declaring).equals(name)) {
            declaring = declaring.getSuperclass();
        }
        initialise(declaring == null ? c : declaring);
    }

    /**
     * {@code Class.forName(name, initialize, loader)}: a JDK class the run copies, from a run's loader, is the run's
     * copy ({@link Program#loadNameIn}); with {@code initialize}, the run's initialisation of it.
     */
    public static Class<?> forName(String name, boolean initialize, ClassLoader loader) throws ClassNotFoundException {
        Class<?> c;
        Program.Loader run = Program.runsLoader(loader);
        if (run != null) {
            String loaded = run.program().loadNameIn(name);
            // A copy is the run's loader's, whatever loader of the program's own is asked.
            c = Class.forName(loaded, false, loaded.equals(name) ? loader : run);
        } else {
            try {
                c = Class.forName(
                        loader == null ? name : Program.loadName(name),
                        false,
                        loader); // java.util.logging's: the run's
            } catch (ClassNotFoundException e) {
                c = Class.forName(name, false, loader);
            }
        }
        if (initialize) {
            initialise(c);
            // The JVM's part, of the class found (a copy, not the host's): nothing, for a class whose initialiser the
            // run has.
            Class.forName(Program.definedName(c), true, c.getClassLoader());
        }
        return c;
    }

    /**
     * Before {@code Class.forName(name)}: the name to load. In a run, a JDK class the run copies is its copy
     * ({@link Program#loadNameIn}); outside one, {@code java.util.logging}'s ({@link Program#loadName}).
     */
    public static String loadName(String name) {
        Ctx c = Engine.current();
        return c != null ? Machine.of(c).program.loadNameIn(name) : Program.loadName(name);
    }

    /** {@code loader.loadClass(name)} in the program's code: from a run's loader, a JDK class it copies is its copy. */
    public static Class<?> loadClass(ClassLoader loader, String name) throws ClassNotFoundException {
        Program.Loader run = Program.runsLoader(loader);
        String loaded = run == null ? name : run.program().loadNameIn(name);
        return (loaded.equals(name) ? loader : run).loadClass(loaded); // A copy is the run's loader's, as in forName.
    }

    /** {@link #loadClass}, for a {@code URLClassLoader}. */
    public static Class<?> loadClass(java.net.URLClassLoader loader, String name) throws ClassNotFoundException {
        return loadClass((ClassLoader) loader, name);
    }

    /** {@link #loadClass}, for a {@code SecureClassLoader}. */
    public static Class<?> loadClass(java.security.SecureClassLoader loader, String name)
            throws ClassNotFoundException {
        return loadClass((ClassLoader) loader, name);
    }

    /**
     * The parent of a class loader the program makes, in place of {@code given}: itself if it reaches the run, else a
     * {@link RunParent} for it. {@code url}: for a {@code URLClassLoader}, whose classes are rewritten as the JVM defines
     * them, by the host agent; without that the run ends, as they would run unseen.
     */
    public static ClassLoader parent(ClassLoader given, boolean url) {
        Ctx c = Engine.current();
        if (c == null) {
            return given;
        }
        if (url && !nz.rd.determino.internal.host.HostAgent.ensureInstalled()) {
            Rt.unsupported(
                    "the classes of a URLClassLoader run as they are, outside the sandbox, without determino's host agent"
                            + " (the JVM refused to load it)");
        }
        return Program.runsLoader(given) != null
                ? given
                : new RunParent(given, Machine.of(c).world.nodes.node(c).loader);
    }

    /** The parent of a class loader made without naming one: the run's system class loader, the program's own. */
    public static ClassLoader systemParent() {
        Ctx c = Engine.current();
        return c == null
                ? ClassLoader.getSystemClassLoader()
                : Machine.of(c).world.nodes.node(c).loader;
    }

    /** {@code loader.getParent()} as the program is to see it: no loader of determino's. */
    public static ClassLoader parentGiven(ClassLoader parent) {
        return parent instanceof RunParent p
                ? p.getParent()
                : parent != null && parent == Program.class.getClassLoader() && Engine.current() != null
                        ? ClassLoader.getPlatformClassLoader()
                        : parent;
    }

    /** {@code lookup.findClass(name)} in the program's code: a JDK class the run copies is the run's copy. */
    public static Class<?> findClass(java.lang.invoke.MethodHandles.Lookup lookup, String name)
            throws ClassNotFoundException, IllegalAccessException {
        return lookup.findClass(
                Program.loaderOf(lookup.lookupClass()) instanceof Program.Loader l
                        ? l.program().loadNameIn(name)
                        : name);
    }

    /** After {@code Class.forName(name)}: the class it found, initialised as the run models it. */
    public static Class<?> initialised(Class<?> c) {
        initialise(c);
        return c;
    }

    public static void clinitEnter() {
        Ctx c = ctx();
        Machine.of(c).classInit.clinit(c, 1, null);
    }

    public static void clinitExit(String className) {
        Ctx c = ctx();
        Machine.of(c).classInit.clinit(c, -1, className);
    }

    /** The program's code is about to call {@code loader}'s {@code loadClass} or {@code findClass} itself. */
    public static void loads(ClassLoader loader, String method) {
        Machine.of(ctx()).classInit.loads(loader, method);
    }

    /** A class loader of the program's own starts loading a class ({@link ClassInit#loadingEnter}). */
    public static void loadingEnter(ClassLoader loader, String method) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).classInit.loadingEnter(c, loader, method);
        }
    }

    public static void loadingExit(ClassLoader loader, String method) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).classInit.loadingExit(c);
        }
    }

    /**
     * As {@link #clinitEnter}, for a copy not stepped inside (SiteRewriter), whose static initialiser the JVM runs once
     * per loader, and which may also be initialised outside a run (then this does nothing).
     */
    public static void copyClinitEnter() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).classInit.clinit(c, 1, null);
        }
    }

    /**
     * As {@link #clinitExit}, for {@link #copyClinitEnter}. The class isn't recorded as one the node initialised: a
     * reused loader's run doesn't initialise it again, and the two runs are to be the same.
     */
    public static void copyClinitExit() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).classInit.clinit(c, -1, null);
        }
    }

    /**
     * The bytes of a class the program defines at run time ({@code LoaderCalls.definesClass}): rewritten by the
     * run's program, like the classes it loads. Outside a run, as they are.
     */
    public static byte[] definedClass(byte[] bytes) {
        Ctx c = Engine.current();
        if (c == null || bytes == null) {
            return bytes;
        }
        CrossingsRt.arrays();
        Program.Loader loader = Machine.of(c).world.nodes.node(c).loader;
        // Which loader defines it isn't known here: every class it names is taken to be there.
        return loader.program().defined(bytes, loader, name -> true);
    }

    /** A class defined at run time, initialising: found by the name its fields' sites give it ({@code SiteRewriter.registered}). */
    public static void classDefined(java.lang.invoke.MethodHandles.Lookup self, String name) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine m = Machine.of(c);
            Program.Loader loader = m.world.nodes.node(c).loader;
            loader.register(name, self.lookupClass());
            m.loadedClasses.add(name); // The constants its stores write may be promised (Sites.constants).
        }
    }

    /** A slice of an array (defineClass's {@code b, off, len}), rewritten: always a whole array of its own. */
    public static byte[] definedClass(byte[] bytes, int off, int len) {
        java.util.Objects.checkFromIndexSize(off, len, bytes.length);
        CrossingsRt.arrays();
        return definedClass(
                off == 0 && len == bytes.length ? bytes : java.util.Arrays.copyOfRange(bytes, off, off + len));
    }

    /** Whether a method defines a class from bytes: {@code Lookup}'s, or the JDK's class loaders'. */
    private static boolean definesClass(java.lang.reflect.Method method) {
        String name = method.getName();
        Class<?> declaring = method.getDeclaringClass();
        return (name.equals("defineClass")
                        || name.equals("defineHiddenClass")
                        || name.equals("defineHiddenClassWithClassData"))
                && (declaring == java.lang.invoke.MethodHandles.Lookup.class
                        || ClassLoader.class.isAssignableFrom(declaring) && declaring.getClassLoader() == null);
    }

    /**
     * {@code Method.invoke}'s arguments, with the bytes rewritten if the method defines a class from them
     * ({@link #definedClass(byte[])}); anything else, as they are (the call fails as it would have).
     */
    public static Object[] definedClassArguments(java.lang.reflect.Method method, Object receiver, Object[] args) {
        if (method != null && java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
            initialiseReflected(method.getDeclaringClass());
        }
        if (method == null || args == null || !definesClass(method)) {
            return args;
        }
        CrossingsRt.arrays();
        Class<?>[] types = method.getParameterTypes();
        Object[] out = args.clone(); // The program's own array stays as it was.
        for (int i = 0; i < types.length && i < args.length; i++) {
            if (types[i] == byte[].class && args[i] instanceof byte[] bytes) {
                if (i + 2 < types.length
                        && types[i + 1] == int.class
                        && types[i + 2] == int.class
                        && i + 2 < args.length
                        && args[i + 1] instanceof Integer off
                        && args[i + 2] instanceof Integer len) {
                    if (off < 0 || len < 0 || off > bytes.length - len) {
                        return args;
                    }
                    byte[] whole = definedClass(bytes, off, len);
                    out[i + 1] = 0;
                    out[i + 2] = whole.length;
                    out[i] = whole;
                } else {
                    out[i] = definedClass(bytes);
                }
                return out;
            }
            if (types[i] == java.nio.ByteBuffer.class && args[i] instanceof java.nio.ByteBuffer buffer) {
                out[i] = definedClass(buffer);
                return out;
            }
        }
        return args;
    }

    private static final java.lang.invoke.MethodHandle DEFINED_CLASS;

    static {
        try {
            DEFINED_CLASS = java.lang.invoke.MethodHandles.lookup()
                    .findStatic(
                            ClassesRt.class,
                            "definedClass",
                            java.lang.invoke.MethodType.methodType(byte[].class, byte[].class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * A handle the program got from {@code Lookup.findVirtual} or {@code unreflect}: if it is {@code Lookup.defineClass}
     * or {@code defineHiddenClass}, one that rewrites the bytes first; any other, as it is.
     */
    public static java.lang.invoke.MethodHandle definingClass(java.lang.invoke.MethodHandle handle) {
        java.lang.invoke.MethodType type = handle.type();
        if (type.parameterCount() < 2
                || type.parameterType(0) != java.lang.invoke.MethodHandles.Lookup.class
                || type.parameterType(1) != byte[].class) {
            return handle;
        }
        try {
            java.lang.invoke.MethodHandleInfo info =
                    java.lang.invoke.MethodHandles.lookup().revealDirect(handle);
            if (info.getDeclaringClass() != java.lang.invoke.MethodHandles.Lookup.class
                    || !info.getName().startsWith("define")) {
                return handle;
            }
        } catch (IllegalArgumentException e) {
            return handle; // Not a direct handle (or not one we may see): not the JDK's method.
        }
        return java.lang.invoke.MethodHandles.filterArguments(handle, 1, DEFINED_CLASS);
    }

    /** A buffer's remaining bytes, rewritten: the buffer is used up, as defineClass would leave it. */
    public static java.nio.ByteBuffer definedClass(java.nio.ByteBuffer buffer) {
        byte[] bytes = new byte[buffer.remaining()];
        buffer.duplicate().get(bytes);
        byte[] out = definedClass(bytes);
        if (out == bytes) {
            return buffer;
        }
        buffer.position(buffer.limit());
        return java.nio.ByteBuffer.wrap(out);
    }

    @InsteadOf(value = "java.lang.ClassLoader.getSystemClassLoader", in = InsteadOf.Code.ALL)
    public static ClassLoader systemClassLoader() {
        Ctx c = Engine.current();
        return c == null
                ? ClassLoader.getSystemClassLoader()
                : Machine.of(c).world.nodes.node(c).loader;
    }

    /** Whether {@code m} is a static final the rewriter made writable ({@link Program#unfinalled}). */
    private static boolean unfinalled(java.lang.reflect.Member m) {
        Class<?> c = m.getDeclaringClass();
        return m instanceof java.lang.reflect.Field
                && Program.loaderOf(c) instanceof Program.Loader l
                && l.program().unfinalled.contains(Program.definedName(c) + "." + m.getName());
    }

    /** {@code getModifiers()} of a field or other member: {@code final} where the program wrote it. */
    public static int fieldModifiers(java.lang.reflect.Member m) {
        return m.getModifiers() | (unfinalled(m) ? java.lang.reflect.Modifier.FINAL : 0);
    }

    /** {@code accessFlags()}, with {@code FINAL} where the program wrote it. */
    public static java.util.Set<java.lang.reflect.AccessFlag> fieldAccessFlags(java.lang.reflect.Member m) {
        if (!unfinalled(m)) {
            return m.accessFlags();
        }
        java.util.Set<java.lang.reflect.AccessFlag> flags = java.util.EnumSet.copyOf(m.accessFlags());
        flags.add(java.lang.reflect.AccessFlag.FINAL);
        return java.util.Collections.unmodifiableSet(flags);
    }

    /** {@code toString()}, with {@code final} where the program wrote it: after {@code static}, as the JDK orders them. */
    public static String fieldToString(java.lang.reflect.Member m) {
        return finalAfterStatic(m, m.toString());
    }

    /** {@code toGenericString()}, as {@link #fieldToString}. */
    public static String fieldToGenericString(java.lang.reflect.Member m) {
        return finalAfterStatic(m, ((java.lang.reflect.Field) m).toGenericString());
    }

    private static String finalAfterStatic(java.lang.reflect.Member m, String s) {
        int at = unfinalled(m) ? s.indexOf("static ") : -1;
        return at < 0 ? s : s.substring(0, at) + "static final " + s.substring(at + "static ".length());
    }

    /**
     * {@code Field.get} and its kin: a static field's class is initialised first, as the JVM's reflection does (a class
     * loaded by {@code ClassLoader.loadClass}, never initialised, then read by reflection: LZ4Factory's
     * {@code classInstance}).
     */
    public static void fieldAccess(java.lang.reflect.Field f) {
        if (f != null && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
            initialise(f.getDeclaringClass());
        }
    }

    /**
     * Before {@code Field.set}, or {@code setInt} and the like ({@code primitive} names the type, the value boxed): a
     * static final can't be set, as the JDK has it, though the rewriter made it writable. Then the call is made.
     */
    public static void fieldSet(java.lang.reflect.Field f, Object value, String primitive)
            throws IllegalAccessException {
        fieldAccess(f);
        if (unfinalled(f)) {
            String to = primitive != null
                    ? "(" + primitive + ")" + value
                    : value == null ? "null value" : value.getClass().getName();
            throw new IllegalAccessException(
                    "Can not set static final " + f.getType().getName() + " field "
                            + f.getDeclaringClass().getName() + "." + f.getName() + " to " + to);
        }
    }
}
