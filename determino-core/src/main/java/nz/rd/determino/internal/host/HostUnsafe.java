package nz.rd.determino.internal.host;

import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;

/**
 * The JDK's trusted lookup, and the few {@code jdk.internal.misc.Unsafe} calls determino's own host code makes (field
 * offsets, reads and writes by offset, a class defined in the boot loader), without {@code sun.misc.Unsafe}: JDK 24
 * and later print a warning the first time one of its memory-access methods is called (JEP 471), and a user's first
 * run should print no JVM warning.
 *
 * <p>The lookup comes through the host agent ({@link HostAgent#loaded}), which has {@code java.base} export
 * {@code jdk.internal.misc} to determino's module (on a class path, the unnamed module of its loader, which the test
 * classes share: what {@code --add-exports java.base/jdk.internal.misc=ALL-UNNAMED} would give them). This loads the
 * agent when the first scenario is made, before the run asks for the rest of it. Without the agent (it couldn't be loaded) it comes from
 * {@code sun.misc.Unsafe}, as before, and the JDK warns then. Each method here behaves as {@code sun.misc.Unsafe}'s of
 * the same name did, refusals included, so the callers that moved here do what they did.
 */
public final class HostUnsafe {
    private HostUnsafe() {}

    /** How {@link #TRUSTED} was had: {@code agent}, {@code sun.misc.Unsafe}, or {@code none} (it is null). */
    static final String SOURCE;

    /** The JDK's own lookup, which may reach anything; null if the JVM wouldn't give it. */
    public static final MethodHandles.Lookup TRUSTED;

    static {
        String source = "none";
        MethodHandles.Lookup trusted = null;
        try {
            trusted = viaAgent();
            source = "agent";
        } catch (Throwable e) {
            try {
                trusted = viaSunMiscUnsafe();
                source = "sun.misc.Unsafe";
            } catch (Throwable f) {
                // None: the callers say what they can't do without it.
            }
        }
        SOURCE = source;
        TRUSTED = trusted;
    }

    private static final Class<?> UNSAFE_CLASS = unsafeClass();
    private static final Object UNSAFE = unsafe();

    private static final MethodHandle OBJECT_FIELD_OFFSET = handle("objectFieldOffset", long.class, Field.class);
    private static final MethodHandle STATIC_FIELD_OFFSET = handle("staticFieldOffset", long.class, Field.class);
    private static final MethodHandle STATIC_FIELD_BASE = handle("staticFieldBase", Object.class, Field.class);
    private static final MethodHandle GET_REFERENCE = handle("getReference", Object.class, Object.class, long.class);
    private static final MethodHandle PUT_REFERENCE =
            handle("putReference", void.class, Object.class, long.class, Object.class);
    private static final MethodHandle PUT_REFERENCE_VOLATILE =
            handle("putReferenceVolatile", void.class, Object.class, long.class, Object.class);
    private static final MethodHandle GET_LONG = handle("getLong", long.class, Object.class, long.class);
    private static final MethodHandle PUT_LONG = handle("putLong", void.class, Object.class, long.class, long.class);
    private static final MethodHandle GET_INT = handle("getInt", int.class, Object.class, long.class);
    private static final MethodHandle PUT_INT = handle("putInt", void.class, Object.class, long.class, int.class);
    private static final MethodHandle GET_SHORT = handle("getShort", short.class, Object.class, long.class);
    private static final MethodHandle PUT_SHORT = handle("putShort", void.class, Object.class, long.class, short.class);
    private static final MethodHandle GET_BYTE = handle("getByte", byte.class, Object.class, long.class);
    private static final MethodHandle PUT_BYTE = handle("putByte", void.class, Object.class, long.class, byte.class);
    private static final MethodHandle GET_AND_ADD_INT =
            handle("getAndAddInt", int.class, Object.class, long.class, int.class);
    private static final MethodHandle ARRAY_INDEX_SCALE = handle("arrayIndexScale", int.class, Class.class);
    /** {@code int} before JDK 25, {@code long} from it: as a {@code long} here. */
    private static final MethodHandle ARRAY_BASE_OFFSET = arrayBaseOffset();

    private static final MethodHandle DEFINE_CLASS = handle(
            "defineClass",
            Class.class,
            String.class,
            byte[].class,
            int.class,
            int.class,
            ClassLoader.class,
            java.security.ProtectionDomain.class);

    /** The lookup by the host agent: {@code java.base} exports {@code jdk.internal.misc} to this module. */
    private static MethodHandles.Lookup viaAgent() throws Throwable {
        Instrumentation inst = HostAgent.loaded();
        if (inst == null) {
            throw new IllegalStateException("no host agent");
        }
        Module base = Object.class.getModule();
        inst.redefineModule(
                base,
                Set.of(),
                Map.of("jdk.internal.misc", Set.of(HostUnsafe.class.getModule())),
                Map.of(),
                Set.of(),
                Map.of());
        Class<?> u = Class.forName("jdk.internal.misc.Unsafe");
        MethodHandles.Lookup own = MethodHandles.lookup();
        Object unsafe = own.findStatic(u, "getUnsafe", MethodType.methodType(u)).invoke();
        Field impl = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        Object fieldBase = own.findVirtual(u, "staticFieldBase", MethodType.methodType(Object.class, Field.class))
                .invoke(unsafe, impl);
        long offset = (long) own.findVirtual(u, "staticFieldOffset", MethodType.methodType(long.class, Field.class))
                .invoke(unsafe, impl);
        return (MethodHandles.Lookup)
                own.findVirtual(u, "getReference", MethodType.methodType(Object.class, Object.class, long.class))
                        .invoke(unsafe, fieldBase, offset);
    }

    /** The lookup as determino had it before: by {@code sun.misc.Unsafe} (JDK 24 and later warn once). */
    @SuppressWarnings({"deprecation", "removal"})
    private static MethodHandles.Lookup viaSunMiscUnsafe() throws ReflectiveOperationException {
        Field theUnsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe) theUnsafe.get(null);
        Field impl = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
        return (MethodHandles.Lookup) unsafe.getObject(unsafe.staticFieldBase(impl), unsafe.staticFieldOffset(impl));
    }

    private static Class<?> unsafeClass() {
        try {
            return TRUSTED == null ? null : TRUSTED.findClass("jdk.internal.misc.Unsafe");
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static Object unsafe() {
        if (UNSAFE_CLASS == null) {
            return null;
        }
        try {
            return TRUSTED.findStatic(UNSAFE_CLASS, "getUnsafe", MethodType.methodType(UNSAFE_CLASS))
                    .invoke();
        } catch (Throwable e) {
            return null;
        }
    }

    private static MethodHandle handle(String name, Class<?> returns, Class<?>... params) {
        if (UNSAFE == null) {
            return null;
        }
        try {
            return TRUSTED.findVirtual(UNSAFE_CLASS, name, MethodType.methodType(returns, params))
                    .bindTo(UNSAFE);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static MethodHandle arrayBaseOffset() {
        MethodHandle h = handle("arrayBaseOffset", long.class, Class.class);
        if (h == null) {
            h = handle("arrayBaseOffset", int.class, Class.class);
        }
        return h == null ? null : h.asType(MethodType.methodType(long.class, Class.class));
    }

    /**
     * {@code shouldBeInitialized(Class)}, where {@code sun.misc.Unsafe} still has it (JDK 21; JDK 22 took it out),
     * else null: as before, so that a run walks the same statics on each JDK it did.
     */
    public static MethodHandle shouldBeInitialized() {
        try {
            sun.misc.Unsafe.class.getMethod("shouldBeInitialized", Class.class);
        } catch (NoSuchMethodException e) {
            return null;
        }
        return SHOULD_BE_INITIALIZED;
    }

    private static final MethodHandle SHOULD_BE_INITIALIZED = handle("shouldBeInitialized", boolean.class, Class.class);

    /** Whether the calls here can be made: false if the JVM gave no trusted lookup. */
    public static boolean available() {
        return DEFINE_CLASS != null;
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("no jdk.internal.misc.Unsafe: the JVM gave determino no trusted lookup");
    }

    /** As {@code sun.misc.Unsafe}'s, which refuses a hidden class's field and a record's. */
    private static void refuseHiddenAndRecords(Field f) {
        Class<?> c = f.getDeclaringClass();
        if (c.isHidden()) {
            throw new UnsupportedOperationException("can't get field offset on a hidden class: " + f);
        }
        if (c.isRecord()) {
            throw new UnsupportedOperationException("can't get field offset on a record class: " + f);
        }
    }

    public static long objectFieldOffset(Field f) {
        refuseHiddenAndRecords(f);
        try {
            return (long) required(OBJECT_FIELD_OFFSET).invokeExact(f);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static long staticFieldOffset(Field f) {
        refuseHiddenAndRecords(f);
        try {
            return (long) required(STATIC_FIELD_OFFSET).invokeExact(f);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static Object staticFieldBase(Field f) {
        refuseHiddenAndRecords(f);
        try {
            return (Object) required(STATIC_FIELD_BASE).invokeExact(f);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /** The value of a static field, by its offset: what {@code sun.misc.Unsafe}'s three calls gave. */
    public static Object getStatic(Field f) {
        return getReference(staticFieldBase(f), staticFieldOffset(f));
    }

    /** Sets a static field, a final one too, to {@code v}, which is of the field's type, or its box. */
    public static void putStatic(Field f, Object v) {
        Object base = staticFieldBase(f);
        long offset = staticFieldOffset(f);
        Class<?> type = f.getType();
        if (type == long.class) {
            putLong(base, offset, (long) v);
        } else if (type == double.class) {
            putLong(base, offset, Double.doubleToRawLongBits((double) v));
        } else if (type == int.class) {
            putInt(base, offset, (int) v);
        } else if (type == float.class) {
            putInt(base, offset, Float.floatToRawIntBits((float) v));
        } else if (type == short.class) {
            putShort(base, offset, (short) v);
        } else if (type == char.class) {
            putShort(base, offset, (short) (char) v);
        } else if (type == byte.class) {
            putByte(base, offset, (byte) v);
        } else if (type == boolean.class) {
            putByte(base, offset, (byte) ((boolean) v ? 1 : 0));
        } else {
            putReference(base, offset, v);
        }
    }

    public static Object getReference(Object o, long offset) {
        try {
            return (Object) required(GET_REFERENCE).invokeExact(o, offset);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static void putReference(Object o, long offset, Object v) {
        try {
            required(PUT_REFERENCE).invokeExact(o, offset, v);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static void putReferenceVolatile(Object o, long offset, Object v) {
        try {
            required(PUT_REFERENCE_VOLATILE).invokeExact(o, offset, v);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static long getLong(Object o, long offset) {
        try {
            return (long) required(GET_LONG).invokeExact(o, offset);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static void putLong(Object o, long offset, long v) {
        try {
            required(PUT_LONG).invokeExact(o, offset, v);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static int getInt(Object o, long offset) {
        try {
            return (int) required(GET_INT).invokeExact(o, offset);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static void putInt(Object o, long offset, int v) {
        try {
            required(PUT_INT).invokeExact(o, offset, v);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static short getShort(Object o, long offset) {
        try {
            return (short) required(GET_SHORT).invokeExact(o, offset);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static void putShort(Object o, long offset, short v) {
        try {
            required(PUT_SHORT).invokeExact(o, offset, v);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static byte getByte(Object o, long offset) {
        try {
            return (byte) required(GET_BYTE).invokeExact(o, offset);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static void putByte(Object o, long offset, byte v) {
        try {
            required(PUT_BYTE).invokeExact(o, offset, v);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static int getAndAddInt(Object o, long offset, int delta) {
        try {
            return (int) required(GET_AND_ADD_INT).invokeExact(o, offset, delta);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static long arrayBaseOffset(Class<?> arrayClass) {
        try {
            return (long) required(ARRAY_BASE_OFFSET).invokeExact(arrayClass);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    public static int arrayIndexScale(Class<?> arrayClass) {
        try {
            return (int) required(ARRAY_INDEX_SCALE).invokeExact(arrayClass);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * Defines a class in the boot loader, in no package of the JDK's: what appending a jar to the boot class path
     * gave, without the JVM's warning that class data sharing is then only for the boot loader's classes.
     */
    static Class<?> defineInBootLoader(String binaryName, byte[] bytes) {
        try {
            return (Class<?>) required(DEFINE_CLASS)
                    .invokeExact(
                            binaryName, bytes, 0, bytes.length, (ClassLoader) null, (java.security.ProtectionDomain)
                                    null);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    private static MethodHandle required(MethodHandle h) {
        if (h == null) {
            throw unavailable();
        }
        return h;
    }

    private static RuntimeException rethrow(Throwable e) {
        if (e instanceof RuntimeException r) {
            throw r;
        }
        if (e instanceof Error err) {
            throw err;
        }
        throw new IllegalStateException(e);
    }
}
