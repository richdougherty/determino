package nz.rd.determino.internal.engine;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;

/**
 * Which processors the calling thread may run on: Linux's {@code sched_setaffinity} and its like, through
 * {@code java.lang.foreign}, by reflection since that is a preview in Java 21. Elsewhere, or where any of it is missing,
 * {@link #available} is false.
 */
final class Affinity {
    /** How many processors a mask holds: 1,024, as glibc's {@code cpu_set_t}. */
    static final int MOST = 1024;

    private static final MethodHandle SET;
    private static final MethodHandle GET;
    private static final MethodHandle CURRENT;
    private static final MethodHandle MASK;
    private static final MethodHandle BYTES;

    static {
        MethodHandle set = null;
        MethodHandle get = null;
        MethodHandle current = null;
        MethodHandle mask = null;
        MethodHandle bytes = null;
        if (System.getProperty("os.name").equals("Linux")) {
            try {
                Class<?> segment = Class.forName("java.lang.foreign.MemorySegment");
                Class<?> layout = Class.forName("java.lang.foreign.MemoryLayout");
                Class<?> values = Class.forName("java.lang.foreign.ValueLayout");
                Object i = values.getField("JAVA_INT").get(null);
                Object l = values.getField("JAVA_LONG").get(null);
                Object p = values.getField("ADDRESS").get(null);
                Class<?> arena = Class.forName("java.lang.foreign.Arena");
                MethodHandles.Lookup look = MethodHandles.publicLookup();
                mask = look.findVirtual(arena, "allocate", MethodType.methodType(segment, long.class, long.class))
                        .bindTo(arena.getMethod("ofAuto").invoke(null))
                        .asType(MethodType.methodType(Object.class, long.class, long.class));
                bytes = look.findVirtual(segment, "asByteBuffer", MethodType.methodType(ByteBuffer.class))
                        .asType(MethodType.methodType(ByteBuffer.class, Object.class));
                MethodType masks = MethodType.methodType(int.class, int.class, long.class, Object.class);
                get = function("sched_getaffinity", layout, i, i, l, p).asType(masks);
                current = function("sched_getcpu", layout, i).asType(MethodType.methodType(int.class));
                set = function("sched_setaffinity", layout, i, i, l, p).asType(masks); // Last: it says all are there.
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                set = null; // Not on this JDK or system.
            }
        }
        SET = set;
        GET = get;
        CURRENT = current;
        MASK = mask;
        BYTES = bytes;
    }

    private Affinity() {}

    private static MethodHandle function(String name, Class<?> layout, Object returns, Object... takes)
            throws ReflectiveOperationException {
        Class<?> linker = Class.forName("java.lang.foreign.Linker");
        Class<?> segment = Class.forName("java.lang.foreign.MemorySegment");
        Class<?> descriptor = Class.forName("java.lang.foreign.FunctionDescriptor");
        Object options = Array.newInstance(Class.forName("java.lang.foreign.Linker$Option"), 0);
        Object layouts = Array.newInstance(layout, takes.length);
        for (int i = 0; i < takes.length; i++) {
            Array.set(layouts, i, takes[i]);
        }
        Object it = linker.getMethod("nativeLinker").invoke(null);
        Object library = linker.getMethod("defaultLookup").invoke(it);
        Object symbol = ((Optional<?>) Class.forName("java.lang.foreign.SymbolLookup")
                        .getMethod("find", String.class)
                        .invoke(library, name))
                .orElseThrow(() -> new NoSuchMethodException(name));
        Object shape = descriptor.getMethod("of", layout, layouts.getClass()).invoke(null, returns, layouts);
        return (MethodHandle) linker.getMethod("downcallHandle", segment, descriptor, options.getClass())
                .invoke(it, symbol, shape, options);
    }

    static boolean available() {
        return SET != null;
    }

    /** The processor the caller is on now, or -1. */
    static int current() {
        try {
            return (int) CURRENT.invokeExact();
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** An empty mask. */
    static Object mask() {
        try {
            return (Object) MASK.invokeExact(MOST / 8L, 8L);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Fills {@code mask} with the processors the caller may run on; whether the system said. */
    static boolean get(Object mask) {
        try {
            return (int) GET.invokeExact(0, MOST / 8L, mask) >= 0;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Keeps the caller to the processors of {@code mask}. */
    static boolean set(Object mask) {
        try {
            return (int) SET.invokeExact(0, MOST / 8L, mask) == 0;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** A mask of each one processor, made when first asked for: a race makes one twice. */
    private static final java.util.concurrent.atomic.AtomicReferenceArray<Object> ONLY =
            new java.util.concurrent.atomic.AtomicReferenceArray<>(MOST);

    /** Keeps the caller to {@code processor}. */
    static boolean pin(int processor) {
        Object m = ONLY.get(processor);
        if (m == null) {
            m = mask();
            bytes(m).putLong(processor / 64 * 8, 1L << processor % 64);
            ONLY.set(processor, m);
        }
        return set(m);
    }

    static boolean has(Object mask, int processor) {
        return (bytes(mask).getLong(processor / 64 * 8) & 1L << processor % 64) != 0;
    }

    private static ByteBuffer bytes(Object mask) {
        try {
            return ((ByteBuffer) BYTES.invokeExact(mask)).order(ByteOrder.nativeOrder());
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
