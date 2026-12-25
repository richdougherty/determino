package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;
import static nz.rd.determino.internal.sandbox.Rt.trusted;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Hooks for {@code jdk.internal.misc.Unsafe} and {@code sun.misc.Unsafe}: the field offsets the run gives out, memory
 * accesses by offset on the run's memory ({@link UnsafeAccess}), fences and parks; the calls that are none of these
 * are made for real.
 */
public final class UnsafeRt {
    private UnsafeRt() {}

    // ---- jdk.internal.misc.Unsafe, as surrogate JDK classes use it: unsafe_method(the null receiver, its arguments)
    // ----

    public static long unsafe_objectFieldOffset(Object u, Class<?> c, String name) {
        Ctx x = ctx();
        return Machine.of(x).unsafe.fieldOffset(c, name);
    }

    public static long unsafe_objectFieldOffset(Object u, java.lang.reflect.Field f) {
        Ctx x = ctx();
        return Machine.of(x).unsafe.fieldOffset(f);
    }

    public static long unsafe_staticFieldOffset(Object u, java.lang.reflect.Field f) {
        Ctx x = ctx();
        return Machine.of(x).unsafe.fieldOffset(f);
    }

    /** A static field's "base" is its class: an access through it names the field, and the object is ignored. */
    public static Object unsafe_staticFieldBase(Object u, java.lang.reflect.Field f) {
        return f.getDeclaringClass();
    }

    public static int unsafe_arrayBaseOffset(Object u, Class<?> arrayClass) {
        return UnsafeAccess.ARRAY_BASE;
    }

    /** JDK 25's {@code arrayBaseOffset}, which returns a long (JDK 21's an int): a hook can't overload on that alone. */
    public static long unsafe_arrayBaseOffsetLong(Object u, Class<?> arrayClass) {
        return UnsafeAccess.ARRAY_BASE;
    }

    public static int unsafe_arrayIndexScale(Object u, Class<?> arrayClass) {
        return 1; // An "offset" into an array is ARRAY_BASE plus the index.
    }

    public static void unsafe_loadFence(Object u) {
        Ctx x = ctx();
        Machine.of(x).fence(x, "loadFence");
    }

    public static void unsafe_storeFence(Object u) {
        Ctx x = ctx();
        Machine.of(x).fence(x, "storeFence");
    }

    public static void unsafe_storeStoreFence(Object u) {
        Ctx x = ctx();
        Machine.of(x).fence(x, "storeStoreFence");
    }

    public static void unsafe_loadLoadFence(Object u) {
        Ctx x = ctx();
        Machine.of(x).fence(x, "loadLoadFence");
    }

    public static void unsafe_fullFence(Object u) {
        Ctx x = ctx();
        Machine.of(x).fence(x, "fullFence");
    }

    /** A memory access through {@code sun.misc.Unsafe}, by its name, with a real offset. */
    public static Object sunUnsafeAccess(String name, Object[] args) {
        Ctx x = ctx();
        return Machine.of(x).unsafe.sunAccess(x, name, args, false);
    }

    /** {@link #sunUnsafeAccess}, where a load gave the offset, or part of it. */
    public static Object sunUnsafeAccessIndexed(String name, Object[] args) {
        Ctx x = ctx();
        return Machine.of(x).unsafe.sunAccess(x, name, args, true);
    }

    /** {@code sun.misc.Unsafe.ensureClassInitialized}: a program's class is the run's to initialise. */
    public static void sunEnsureClassInitialized(Object unsafe, Class<?> c) {
        if (unsafe == null || c == null) {
            throw new NullPointerException();
        }
        ClassesRt.initialise(c);
        ((sun.misc.Unsafe) unsafe).ensureClassInitialized(c);
    }

    /** {@code sun.misc.Unsafe.copyMemory} between arrays: see {@code UnsafeAccess.copyMemory}. */
    public static void sunCopyMemory(
            Object unsafe, Object src, long srcOffset, Object dest, long destOffset, long bytes) {
        if (unsafe == null) {
            throw new NullPointerException();
        }
        Ctx x = ctx();
        Machine.of(x).unsafe.copyMemory(x, src, srcOffset, dest, destOffset, bytes);
    }

    /**
     * Any memory access through {@code Unsafe}, by its name ({@code getIntOpaque}, {@code compareAndSetReference},
     * {@code getAndAddLong}...): the object, the offset, then the operation's own arguments, boxed.
     */
    public static Object unsafeAccess(String name, Object[] args) {
        Ctx x = ctx();
        return Machine.of(x).unsafe.access(x, name, args);
    }

    /** {@link #unsafeAccess}, where a load gave the offset, or part of it. */
    public static Object unsafeAccessIndexed(String name, Object[] args) {
        Ctx x = ctx();
        return Machine.of(x).unsafe.access(x, name, args, true);
    }

    public static void unsafe_park(Object u, boolean absolute, long time) {
        Ctx x = ctx();
        Machine.of(x).parking.park(x, absolute, time);
    }

    public static void unsafe_unpark(Object u, Object thread) {
        Ctx x = ctx();
        Machine.of(x).parking.unpark(x, (Thread) thread);
    }

    private static final java.util.Map<String, java.lang.invoke.MethodHandle> INTERNAL_UNSAFE_CALLS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * A real call of {@code jdk.internal.misc.Unsafe}'s method (the program can't reach it itself: java.base doesn't
     * export it), through the trusted lookup.
     */
    static Object realInternalUnsafe(String name, Class<?>[] types, Object[] args) {
        java.lang.invoke.MethodHandle h =
                INTERNAL_UNSAFE_CALLS.computeIfAbsent(name + java.util.Arrays.toString(types), k -> {
                    try {
                        Class<?> u = UnsafeAccess.INTERNAL_UNSAFE_CLASS;
                        for (java.lang.reflect.Method c : u.getMethods()) {
                            if (c.getName().equals(name) && java.util.Arrays.equals(c.getParameterTypes(), types)) {
                                if (java.lang.reflect.Modifier.isStatic(c.getModifiers())) {
                                    return trusted().unreflect(c);
                                }
                                Object instance = trusted()
                                        .findStatic(u, "getUnsafe", java.lang.invoke.MethodType.methodType(u))
                                        .invoke();
                                return trusted().unreflect(c).bindTo(instance);
                            }
                        }
                        throw new UnsupportedOperationException(
                                "jdk.internal.misc.Unsafe." + name + java.util.Arrays.toString(types));
                    } catch (RuntimeException | Error e) {
                        throw e;
                    } catch (Throwable t) {
                        throw new IllegalStateException(t);
                    }
                });
        try {
            return h.invokeWithArguments(args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * A forwarded call of an {@code Unsafe} that is no access of (object, offset): memory's ({@link UnsafeAccess#memory}),
     * or one made for real ({@code arrayBaseOffset}, {@code freeMemory}...).
     */
    public static Object internalUnsafe(String name, String params, Object[] args) {
        Ctx x = Engine.current();
        if (x != null) {
            Object done = Machine.of(x).unsafe.memory(x, name, params, args);
            if (done != UnsafeAccess.NOT_MEMORY) {
                return done;
            }
        }
        if (args.length > 1 && args[0] != null && args[0].getClass().isArray()) {
            CrossingsRt.all(); // An access the model doesn't see (getLongUnaligned on a byte[]): on memory,
            // after the
            // thread's stores.
        }
        Class<?>[] types = java.lang.invoke.MethodType.fromMethodDescriptorString("(" + params + ")V", null)
                .parameterArray();
        return realInternalUnsafe(name, types, args);
    }
}
