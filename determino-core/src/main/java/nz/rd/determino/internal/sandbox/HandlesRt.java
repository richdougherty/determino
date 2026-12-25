package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * The program's method handles on fields. Such a handle reads or writes memory as it is, and as a part of another handle it
 * may run right after a method of the program's: the thread's own stores go to memory first ({@link CrossingsRt#all}).
 */
public final class HandlesRt {
    private HandlesRt() {}

    private static final MethodHandle STORES_FIRST;

    static {
        try {
            STORES_FIRST =
                    MethodHandles.lookup().findStatic(CrossingsRt.class, "all", MethodType.methodType(void.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The JDK's handle that each of {@link #onMemory}'s has inside: the program may ask which field it is of. */
    private static final Map<MethodHandle, MethodHandle> DIRECT = Collections.synchronizedMap(new WeakHashMap<>());

    /** {@code mine} was given to the program for the JDK's {@code direct}. */
    static void standsFor(MethodHandle mine, MethodHandle direct) {
        DIRECT.put(mine, direct);
    }

    /** {@code h}, which reads or writes a field of the program's, with the thread's stores in memory before it does. */
    public static MethodHandle onMemory(MethodHandle h) {
        Ctx c = Engine.current();
        if (c == null || !Machine.of(c).tso.on) {
            return h; // No store waits.
        }
        MethodHandle after = MethodHandles.foldArguments(h, STORES_FIRST);
        if (h.isVarargsCollector()) {
            after = after.withVarargs(true);
        }
        DIRECT.put(after, h);
        return after;
    }

    private static final MethodHandle READS = teller("reads", String.class, Object.class);
    private static final MethodHandle ELEMENT_READ = teller("elementRead", Object.class, int.class);
    private static final MethodHandle HANDLE_READS = teller("handleReads", VarHandle.class, Object[].class);

    private static MethodHandle teller(String name, Class<?>... of) {
        try {
            return MethodHandles.lookup().findStatic(HandlesRt.class, name, MethodType.methodType(void.class, of));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * {@link #onMemory} of {@code h}, which reads: {@code tells}, given its arguments, tells the model what it is about to read.
     * No other thread steps between the two.
     */
    private static MethodHandle told(MethodHandle h, MethodHandle tells) {
        MethodHandle on = onMemory(h);
        Ctx c = Engine.current();
        if (c == null || Machine.of(c).model == null) {
            return on;
        }
        MethodType given = h.type().changeReturnType(void.class);
        MethodHandle told = MethodHandles.foldArguments(on, tells.asType(given));
        DIRECT.put(told, h);
        return told;
    }

    /** A getter of {@code refc}'s field, or of one it inherits. */
    public static MethodHandle getter(MethodHandle h, Class<?> refc, String name) {
        MethodHandle reads = MethodHandles.insertArguments(READS, 0, key(refc, name));
        return told(h, h.type().parameterCount() == 0 ? MethodHandles.insertArguments(reads, 0, STATIC) : reads);
    }

    /** The field's {@link Sites#key}. */
    private static String key(Class<?> refc, String name) {
        return AtomicsRt.declaring(refc, name) + "." + name;
    }

    private static final Object STATIC = new Object();

    /** A read of {@code o}'s field: of null, a getter throws. */
    private static void reads(String field, Object o) {
        Ctx c = Engine.current();
        if (c != null && o != null) {
            Machine.of(c).memory.readByTheJvm(c, o == STATIC ? null : o, field);
        }
    }

    /** An element getter is about to read {@code array}, or {@code Array.get} or one of its kin has. */
    public static void elementRead(Object array, int index) {
        reads("[" + index + "]", array);
    }

    /** A read by {@code vh}, called through a method handle, at {@code coordinates}. */
    private static void handleReads(VarHandle vh, Object[] coordinates) {
        Ctx c = Engine.current();
        // What is called wrongly throws, once it's called: nothing is read.
        if (c != null && vh != null && vh.coordinateTypes().size() == coordinates.length) {
            Machine.of(c).handles.readByTheJvm(c, vh, coordinates);
        }
    }

    /** {@code f.get(o)}, or one of its kin, has returned. */
    public static void fieldRead(Field f, Object o) {
        Ctx c = Engine.current();
        if (c != null && Machine.of(c).model != null) {
            reads(key(f.getDeclaringClass(), f.getName()), Modifier.isStatic(f.getModifiers()) ? STATIC : o);
        }
    }

    private static boolean onlyReads(VarHandle.AccessMode mode) {
        return switch (mode) {
            case GET, GET_OPAQUE, GET_ACQUIRE, GET_VOLATILE -> true;
            default -> false;
        };
    }

    private static MethodHandle direct(MethodHandle h) {
        return DIRECT.getOrDefault(h, h);
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#findGetter", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandle findGetter(MethodHandles.Lookup lookup, Class<?> refc, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        return getter(lookup.findGetter(refc, name, type), refc, name);
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#findSetter", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandle findSetter(MethodHandles.Lookup lookup, Class<?> refc, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        return onMemory(lookup.findSetter(refc, name, type));
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#unreflectGetter", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandle unreflectGetter(MethodHandles.Lookup lookup, Field f) throws IllegalAccessException {
        return getter(lookup.unreflectGetter(f), f.getDeclaringClass(), f.getName());
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#unreflectSetter", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandle unreflectSetter(MethodHandles.Lookup lookup, Field f) throws IllegalAccessException {
        return onMemory(lookup.unreflectSetter(f));
    }

    @InsteadOf(value = "java.lang.invoke.VarHandle#toMethodHandle", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandle toMethodHandle(VarHandle v, VarHandle.AccessMode mode) {
        MethodHandle h = v.toMethodHandle(mode);
        return onlyReads(mode)
                ? told(h, HANDLE_READS.bindTo(v).asCollector(Object[].class, h.type().parameterCount()))
                : onMemory(h);
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles.varHandleInvoker", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandle varHandleInvoker(VarHandle.AccessMode mode, MethodType type) {
        return invoker(MethodHandles.varHandleInvoker(mode, type), mode);
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles.varHandleExactInvoker", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandle varHandleExactInvoker(VarHandle.AccessMode mode, MethodType type) {
        return invoker(MethodHandles.varHandleExactInvoker(mode, type), mode);
    }

    /** Its first argument is the VarHandle. */
    private static MethodHandle invoker(MethodHandle h, VarHandle.AccessMode mode) {
        return onlyReads(mode)
                ? told(h, HANDLE_READS.asCollector(Object[].class, h.type().parameterCount() - 1))
                : onMemory(h);
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles.arrayElementGetter", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandle arrayElementGetter(Class<?> array) {
        return told(MethodHandles.arrayElementGetter(array), ELEMENT_READ);
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles$Lookup#revealDirect", in = InsteadOf.Code.NOT_COPIES)
    public static MethodHandleInfo revealDirect(MethodHandles.Lookup lookup, MethodHandle h) {
        return lookup.revealDirect(direct(h));
    }

    @InsteadOf(value = "java.lang.invoke.MethodHandles.reflectAs", in = InsteadOf.Code.NOT_COPIES)
    public static <T extends Member> T reflectAs(Class<T> kind, MethodHandle h) {
        return MethodHandles.reflectAs(kind, direct(h));
    }
}
