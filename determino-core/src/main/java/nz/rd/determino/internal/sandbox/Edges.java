package nz.rd.determino.internal.sandbox;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import nz.rd.determino.internal.host.HostUnsafe;

/**
 * What an object's reference fields and elements hold right now, read from the host's memory:
 * the precise collector's edges that the memory model never saw. JDK classes outside the sandbox
 * ({@code ArrayList}, {@code ArrayDeque}, the {@code java.util.concurrent} queues when real)
 * keep guest objects in fields only JDK code writes, and reflection, {@code System.arraycopy} and
 * {@code Unsafe} write guest fields behind the model's back. Without these edges a guest object
 * held only by such a structure would look dead.
 *
 * <p>Only guest and JDK objects are walked, never the host's: classes the sandbox loaded or the
 * bootstrap loader did, minus what leads out of the guest's graph into the host's (classes and
 * loaders, threads' internals, thread groups, modules, reflection, and method handles but for the values bound to them and the
 * handles they are made from). A thread's thread-locals are in its carrier: {@link Threads#roots}. A
 * {@code java.lang.ref.Reference}'s referent is the one edge that must not be strong, and the
 * sandbox's own references keep theirs outside the object anyway.
 */
final class Edges {
    private Edges() {}

    /** Without it, only the model's edges: what the collector saw before. */
    private static final boolean UNSAFE = HostUnsafe.available();

    /** Per class, the offsets of the instance reference fields worth following; empty: none. */
    private static final ClassValue<long[]> OFFSETS = new ClassValue<>() {
        @Override
        protected long[] computeValue(Class<?> c) {
            if (!UNSAFE || !walked(c)) {
                return new long[0];
            }
            boolean handle = isHandle(c);
            List<Long> offsets = new ArrayList<>();
            for (Class<?> k = c;
                    k != null && k != Object.class && k != Thread.class && k != java.lang.ref.Reference.class;
                    k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || handle && !ofAHandle(f)) {
                        continue;
                    }
                    try {
                        long offset = HostUnsafe.objectFieldOffset(f);
                        offsets.add(offset);
                    } catch (RuntimeException e) {
                        // A hidden class (a lambda and what it captured) or a record: read by reflection, below.
                    }
                }
            }
            long[] out = new long[offsets.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = offsets.get(i);
            }
            return out;
        }
    };

    /** Per class, the instance reference fields an offset can't be had for (a lambda's captures, a record's components). */
    private static final ClassValue<Field[]> REFLECTED = new ClassValue<>() {
        @Override
        protected Field[] computeValue(Class<?> c) {
            if (!walked(c) || !(c.isHidden() || c.isRecord())) {
                return new Field[0];
            }
            List<Field> fields = new ArrayList<>();
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                        try {
                            f.setAccessible(true);
                            fields.add(f);
                        } catch (RuntimeException e) {
                            // Not ours to open: then not an edge the collector can see.
                        }
                    }
                }
            }
            return fields.toArray(new Field[0]);
        }
    };

    /** Per class of the run's, its static reference fields: roots. Empty until the class is initialised. */
    static void statics(Class<?> c, Consumer<Object> root) {
        if (!UNSAFE || uninitialised(c)) {
            return; // Reading one would initialise the class, here and now: it holds nothing yet.
        }
        Field[] fields;
        try {
            fields = c.getDeclaredFields();
        } catch (LinkageError e) {
            // Without shouldBeInitialized (JDK 22 on) a class that was only loaded comes here too, and asking for its
            // fields links it. One that can't be linked (its code names a class that isn't there: Netty's Log4JLogger
            // without Log4j) was never initialised, and holds nothing. The error is the class's, not the run's.
            return;
        }
        for (Field f : fields) {
            if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                try {
                    Object v = HostUnsafe.getStatic(f);
                    if (v != null) {
                        root.accept(v);
                    }
                } catch (RuntimeException e) {
                    // A hidden class's: it has none worth the name.
                }
            }
        }
    }

    /** {@code sun.misc.Unsafe.shouldBeInitialized}, or null: JDK 22 took it out, and there is nothing public in its place. */
    private static final java.lang.invoke.MethodHandle SHOULD_BE_INITIALIZED = shouldBeInitialized();

    private static java.lang.invoke.MethodHandle shouldBeInitialized() {
        return HostUnsafe.shouldBeInitialized();
    }

    /** Whether the JVM has yet to initialise {@code c}; false if it can't be told ({@link #statics} copes). */
    static boolean uninitialised(Class<?> c) {
        if (SHOULD_BE_INITIALIZED == null) {
            return false;
        }
        try {
            return (boolean) SHOULD_BE_INITIALIZED.invokeExact(c);
        } catch (Throwable e) {
            return false;
        }
    }

    private static final long[] THREAD_TASK = threadTask();

    /** Where a thread keeps what it runs ({@code Thread.holder.task}): the one edge of a {@code Thread} worth having. */
    private static long[] threadTask() {
        try {
            Field holder = Thread.class.getDeclaredField("holder");
            Field task = holder.getType().getDeclaredField("task");
            long[] offsets = {HostUnsafe.objectFieldOffset(holder), HostUnsafe.objectFieldOffset(task)};
            return offsets;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Calls {@code edge} with each non-null reference {@code o}'s fields or elements hold now. */
    static void forEach(Object o, Consumer<Object> edge) {
        if (o instanceof SeamProxy) {
            edge.accept(SeamsRt.crossedValue(o)); // The sandbox's own object, but JDK code holds the program's by it.
            return;
        }
        Class<?> c = o.getClass();
        if (o instanceof Thread && THREAD_TASK != null) {
            // A thread that has been started and not yet run holds its task, and what that captured, nowhere else.
            Object holder = HostUnsafe.getReference(o, THREAD_TASK[0]);
            Object task = holder == null ? null : HostUnsafe.getReference(holder, THREAD_TASK[1]);
            if (task != null) {
                edge.accept(task);
            }
        }
        if (c.isArray()) {
            if (!c.getComponentType().isPrimitive() && walked(c)) {
                for (Object v : (Object[]) o) {
                    if (v != null) {
                        edge.accept(v);
                    }
                }
            }
            return;
        }
        for (long offset : OFFSETS.get(c)) {
            Object v = HostUnsafe.getReference(o, offset);
            if (v != null) {
                edge.accept(v);
            }
        }
        for (Field f : REFLECTED.get(c)) {
            try {
                Object v = f.get(o);
                if (v != null) {
                    edge.accept(v);
                }
            } catch (IllegalAccessException e) {
                // As above.
            }
        }
    }

    private static boolean isHandle(Class<?> c) {
        return java.lang.invoke.MethodHandle.class.isAssignableFrom(c) || java.lang.invoke.CallSite.class.isAssignableFrom(c);
    }

    /**
     * Whether a field of a method handle's class holds a value bound to it ({@code bindTo}, {@code insertArguments}: a
     * {@code BoundMethodHandle}'s species has a field for each), or another handle.
     */
    private static boolean ofAHandle(Field f) {
        return f.getDeclaringClass().getName().startsWith("java.lang.invoke.BoundMethodHandle$Species_")
                || java.lang.invoke.MethodHandle.class.isAssignableFrom(f.getType());
    }

    /** Guest or JDK, and not a way out into the host's graph. */
    private static boolean walked(Class<?> c) {
        Class<?> element = c;
        while (element.isArray()) {
            element = element.getComponentType();
        }
        ClassLoader loader = element.getClassLoader();
        if (loader != null && Program.loaderOf(element) == null) {
            return false; // The host's own classes, the sandbox's runtime included.
        }
        if (c.isArray()) {
            return true;
        }
        if (isHandle(c)) {
            return true;
        }
        String name = Program.definedName(c); // A copy by its own name: jdk.internal.net.http's are walked.
        return !(Class.class == c
                || ClassLoader.class.isAssignableFrom(c)
                || ThreadGroup.class == c
                || Module.class == c
                || String.class == c
                || name.startsWith("java.lang.invoke.")
                || name.startsWith("java.lang.reflect.")
                || name.startsWith("jdk.internal.")
                || name.startsWith("sun."));
    }
}
