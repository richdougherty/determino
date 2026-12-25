package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Hooks for the JDK's atomics left outside the sandbox, field updaters and VarHandles: each operation goes to the run's
 * memory ({@link Atomics}, {@link Handles}).
 */
public final class AtomicsRt {
    private AtomicsRt() {}

    private static NullPointerException nullReceiver(Ctx c, String name, String desc) {
        return c == null ? new NullPointerException() : Machine.of(c).nulls().call(name, desc);
    }

    /** An operation of one of the JDK's atomics left outside (see {@code Atomics.atomicOp}). */
    public static Object atomicOp(Object atomic, int site, String name, String desc, Object[] args) throws Throwable {
        Ctx c = Engine.current();
        if (c == null || atomic == null) {
            if (atomic == null) {
                throw nullReceiver(c, name, desc);
            }
            java.lang.invoke.MethodHandle h = java.lang.invoke.MethodHandles.publicLookup()
                    .findVirtual(
                            atomic.getClass(),
                            name,
                            java.lang.invoke.MethodType.fromMethodDescriptorString(desc, null));
            Object[] all = new Object[args.length + 1];
            all[0] = atomic;
            System.arraycopy(args, 0, all, 1, args.length);
            return h.invokeWithArguments(all);
        }
        return Machine.of(c).atomics.atomicOp(c, atomic, site, name, desc, args);
    }

    private static final java.lang.invoke.MethodHandle BY_HANDLE, READS;

    /** What {@code Method.invoke} of an atomic's method calls in its place ({@link SeamsRt#invokedNow}). */
    static final java.lang.reflect.Method INVOKED;

    static {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        try {
            INVOKED = AtomicsRt.class.getMethod(
                    "called", java.lang.reflect.Method.class, Class.class, Object[].class);
            BY_HANDLE = lookup.unreflect(INVOKED);
            READS = lookup.findStatic(
                    AtomicsRt.class, "reads", java.lang.invoke.MethodType.methodType(void.class, Object.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Whether {@code m} is a modelled operation of one of the JDK's atomics or field updaters, not of a copy, which steps. */
    private static boolean isOperation(java.lang.reflect.Method m) {
        return m.getDeclaringClass().getName().startsWith("java.util.concurrent.atomic.")
                && !Program.isCopy(m.getDeclaringClass())
                && AtomicCalls.isOperation(
                        org.objectweb.asm.Type.getInternalName(m.getDeclaringClass()),
                        m.getName(),
                        org.objectweb.asm.Type.getMethodDescriptor(m));
    }

    private static final java.util.Set<String> READERS = java.util.Set.of(
            "toString", "byteValue", "shortValue", "intValue", "longValue", "floatValue", "doubleValue");

    /** Whether {@code m}, called on an atomic, has the JDK's code read what it holds, unseen. */
    private static boolean mayRead(java.lang.reflect.Method m) {
        Class<?> c = m.getDeclaringClass();
        return m.getParameterCount() == 0
                && READERS.contains(m.getName())
                && (c == Object.class
                        || c == Number.class
                        || AtomicCalls.isAtomic(org.objectweb.asm.Type.getInternalName(c)));
    }

    private static void reads(Object receiver) {
        Ctx c = Engine.current();
        if (c != null && Atomics.holdsValues(receiver)) {
            Machine.of(c).atomics.readUnseen(c, receiver);
        }
    }

    /**
     * {@code h}, the program's handle on {@code m}: on one of the atomics' operations, one that makes it as a call of it
     * does; null if it is on another method.
     */
    static java.lang.invoke.MethodHandle handle(
            java.lang.invoke.MethodHandle h, java.lang.reflect.Method m, Class<?> caller) {
        java.lang.invoke.MethodType type = h.type();
        if (isOperation(m)) {
            return java.lang.invoke.MethodHandles.insertArguments(BY_HANDLE, 0, m, caller)
                    .asCollector(Object[].class, type.parameterCount())
                    .asType(type);
        }
        return mayRead(m)
                ? java.lang.invoke.MethodHandles.foldArguments(
                        h, READS.asType(java.lang.invoke.MethodType.methodType(void.class, type.parameterType(0))))
                : null;
    }

    /**
     * What {@link #called} takes for {@code m.invoke(receiver, args)}, if {@code m} is an atomic's method that it is for; null if not, or
     * if the JVM would refuse the receiver or an argument.
     */
    static Object[] invocation(java.lang.reflect.Method m, Class<?> caller, Object receiver, Object[] args) {
        if (!(mayRead(m) ? Atomics.holdsValues(receiver) : isOperation(m))
                || !m.getDeclaringClass().isInstance(receiver)
                || m.getParameterCount() != (args == null ? 0 : args.length)) {
            return null;
        }
        Object[] all = new Object[m.getParameterCount() + 1];
        all[0] = receiver;
        for (int i = 1; i < all.length; i++) {
            try {
                // As the parameter's own type: a short given for an int is one.
                all[i] = java.lang.invoke.MethodHandles.identity(m.getParameterTypes()[i - 1])
                        .invoke(args[i - 1]);
            } catch (Throwable e) {
                return null;
            }
        }
        return new Object[] {m, caller, all};
    }

    /** {@code m}, a method of an atomic's, on {@code all}: the receiver, then the arguments. For {@code caller}, by a handle or reflection. */
    public static Object called(java.lang.reflect.Method m, Class<?> caller, Object[] all) throws Throwable {
        Object atomic = java.util.Objects.requireNonNull(all[0]);
        Ctx c = Engine.current();
        if (!isOperation(m)) {
            reads(atomic);
            try {
                return m.invoke(atomic);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        }
        int site = c == null
                ? -1
                : Machine.of(c)
                        .program
                        .sites
                        .call(m.getDeclaringClass().getName(), m.getName(), caller.getSimpleName(), caller.getName());
        return atomicOp(
                atomic,
                site,
                m.getName(),
                org.objectweb.asm.Type.getMethodDescriptor(m),
                java.util.Arrays.copyOfRange(all, 1, all.length));
    }

    /** A field updater the program made: which field it updates (its declaring class, as the field's own accesses name it). */
    public static void updaterCreated(Object updater, Class<?> tclass, String field) {
        Atomics.UPDATERS.put(updater, new String[] {declaring(tclass, field), field});
    }

    /** {@code VarHandle.fullFence()} and the other static fences, by name. */
    public static void varHandleFence(String which) {
        Ctx c = ctx();
        Machine.of(c).fence(c, which);
    }

    /** A VarHandle's result where the call wants an int, long, float or double: a char as the int it widens to. */
    public static Object number(Object result) {
        return result instanceof Character c ? (Object) (int) c : result;
    }

    /** A modelled VarHandle access on a field (see {@code SiteRewriter.varHandle}). */
    public static Object varHandle(java.lang.invoke.VarHandle vh, String mode, Object[] args, int site)
            throws Throwable {
        Ctx c = ctx();
        return Machine.of(c).handles.varHandle(c, vh, mode, args, site);
    }

    /** A field VarHandle the program made: the field's declaring class (binary name), its name, whether static. */
    record HandleField(String owner, String name, boolean isStatic) {}

    /** Field VarHandles the program made, as it named them; {@code describeConstable} can't say for an inherited field. */
    static final java.util.Map<java.lang.invoke.VarHandle, HandleField> HANDLES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** {@link #declaring}'s answers, by class and field name: a class's fields are looked through once, not each run. */
    private static final ClassValue<java.util.Map<String, String>> DECLARING = new ClassValue<>() {
        @Override
        protected java.util.Map<String, String> computeValue(Class<?> type) {
            return new java.util.concurrent.ConcurrentHashMap<>();
        }
    };

    static String declaring(Class<?> c, String name) {
        return DECLARING.get(c).computeIfAbsent(name, n -> findDeclaring(c, n));
    }

    private static String findDeclaring(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                if (f.getName().equals(name)) {
                    return Program.fieldOwner(k);
                }
            }
        }
        return Program.fieldOwner(c);
    }

    /** {@code Lookup.findVarHandle}, recording which field the handle is of. */
    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#findVarHandle", in = InsteadOf.Code.ALL)
    public static java.lang.invoke.VarHandle findVarHandle(
            java.lang.invoke.MethodHandles.Lookup lookup, Class<?> recv, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        java.lang.invoke.VarHandle vh = lookup.findVarHandle(recv, name, type);
        HANDLES.put(vh, new HandleField(declaring(recv, name), name, false));
        return vh;
    }

    /** JDK 25's {@code MhUtil.findVarHandle(lookup, name, type)}: a field of the lookup's own class. */
    public static java.lang.invoke.VarHandle findOwnVarHandle(
            java.lang.invoke.MethodHandles.Lookup lookup, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        return findVarHandle(lookup, lookup.lookupClass(), name, type);
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#findStaticVarHandle", in = InsteadOf.Code.ALL)
    public static java.lang.invoke.VarHandle findStaticVarHandle(
            java.lang.invoke.MethodHandles.Lookup lookup, Class<?> decl, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        java.lang.invoke.VarHandle vh = lookup.findStaticVarHandle(decl, name, type);
        HANDLES.put(vh, new HandleField(declaring(decl, name), name, true));
        ClassesRt.initialise(
                decl); // Its accesses aren't the program's instructions: its class is initialised now (a JVM does so at
        // the first).
        return vh;
    }

    /** {@code Lookup.findStaticGetter}: the field's class initialised now, as {@link #findStaticVarHandle}'s. */
    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#findStaticGetter", in = InsteadOf.Code.NOT_COPIES)
    public static java.lang.invoke.MethodHandle findStaticGetter(
            java.lang.invoke.MethodHandles.Lookup lookup, Class<?> decl, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        java.lang.invoke.MethodHandle mh = lookup.findStaticGetter(decl, name, type);
        ClassesRt.initialise(decl);
        return HandlesRt.getter(mh, decl, name);
    }

    /** {@code Lookup.findStaticSetter}: the field's class initialised now, as {@link #findStaticVarHandle}'s. */
    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#findStaticSetter", in = InsteadOf.Code.NOT_COPIES)
    public static java.lang.invoke.MethodHandle findStaticSetter(
            java.lang.invoke.MethodHandles.Lookup lookup, Class<?> decl, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        java.lang.invoke.MethodHandle mh = lookup.findStaticSetter(decl, name, type);
        ClassesRt.initialise(decl);
        return HandlesRt.onMemory(mh);
    }
}
