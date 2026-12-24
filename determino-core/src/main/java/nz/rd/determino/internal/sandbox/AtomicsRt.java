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

    private static String declaring(Class<?> c, String name) {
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
        return mh;
    }

    /** {@code Lookup.findStaticSetter}: the field's class initialised now, as {@link #findStaticVarHandle}'s. */
    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#findStaticSetter", in = InsteadOf.Code.NOT_COPIES)
    public static java.lang.invoke.MethodHandle findStaticSetter(
            java.lang.invoke.MethodHandles.Lookup lookup, Class<?> decl, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        java.lang.invoke.MethodHandle mh = lookup.findStaticSetter(decl, name, type);
        ClassesRt.initialise(decl);
        return mh;
    }
}
