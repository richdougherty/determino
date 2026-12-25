package nz.rd.determino.internal.sandbox;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * Where a thread leaves stepped code for code that reads memory as it is: what it still has pending of its own goes to
 * memory first. {@link Crossings} has the rule, and says which of these goes where. Each does nothing under a model without
 * store buffers.
 */
public final class CrossingsRt {
    private CrossingsRt() {}

    /** Before a call that may read or write the program's arrays: none of the thread's stores to them waits, to land on top of it. */
    public static void arrays() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).tso.drainArrays(c);
        }
    }

    /**
     * Before {@code o.hashCode()}, where a hook makes the call: {@link #arrays}, if outside code answers it, which may read an
     * array of the program's through {@code o} ({@code Arrays.asList(a)}, {@code ByteBuffer.wrap(b)}, a list of those).
     *
     * @return whether it may
     */
    static boolean forAHash(Object o) {
        if (o == null || !HASH_READS_ARRAYS.get(o.getClass())) {
            return false;
        }
        arrays();
        return true;
    }

    private static final ClassValue<Boolean> HASH_READS_ARRAYS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            if (c == String.class
                    || java.lang.invoke.MethodType.methodType(c).unwrap().returnType() != c
                    || SeedsRt.hashesByIdentity(c)) {
                return false;
            }
            try {
                return !stepped(c.getMethod("hashCode").getDeclaringClass());
            } catch (NoSuchMethodException e) {
                return false;
            }
        }
    };

    /** Before a lookup ({@code Map.get}): {@link #arrays}, and the thread's later loads stay after the call. */
    public static void forALookup() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine machine = Machine.of(c);
            machine.tso.drainArrays(c);
            machine.compiler.loadBarrier(c);
        }
    }

    /** Before a call that is given the program's arrays or objects: all the thread's stores, and its later loads stay after it. */
    public static void all() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).drain(c);
        }
    }

    /** After a store to a field that a class outside reads by its name: all the thread's stores. */
    public static void storedForOutside() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).tso.drainAll(c);
        }
    }

    /**
     * Before a method that may have stored to arrays returns, or throws: {@link #arrays}, if outside code called it ({@code
     * new ArrayList<>(collection)}, the {@code toArray()} of the program's collection). Not if stepped code did: its loads
     * look in the buffer, and the stores may wait there after the return, as they do on a machine.
     */
    public static void methodEnds() {
        Ctx c = leaving();
        if (c != null && Machine.of(c).tso.buffersArrays(c) && calledFromOutside()) {
            Machine.of(c).tso.drainArrays(c);
        }
    }

    /** As {@link #methodEnds}, for a method that serialization calls: it reads the objects' fields too. */
    public static void serializationsMethodEnds() {
        Ctx c = leaving();
        if (c != null && Machine.of(c).tso.buffers(c) && calledFromOutside()) {
            Machine.of(c).tso.drainAll(c);
        }
    }

    /** The run, unless it is over and its threads unwind. */
    private static Ctx leaving() {
        Ctx c = Engine.current();
        return c == null || Machine.of(c).engine().over() ? null : c;
    }

    private static final String SANDBOX = CrossingsRt.class.getPackageName();

    /** Whether outside code called the method that ends: a method handle's own frames count, reflection's don't. */
    private static boolean calledFromOutside() {
        return Walks.walkAll(frames -> {
            java.util.Iterator<Class<?>> callers = frames.<Class<?>>map(StackWalker.StackFrame::getDeclaringClass)
                    .filter(k -> !k.getPackageName().equals(SANDBOX))
                    .skip(1) // The method that ends.
                    .iterator();
            boolean handle = false;
            while (callers.hasNext()) {
                Class<?> k = callers.next();
                String in = k.getPackageName();
                if (in.equals("java.lang.invoke")) {
                    handle = true; // Its next part may read what the method stored.
                } else if (in.equals("java.lang.reflect") || in.equals("jdk.internal.reflect")) {
                    handle = false; // Reflection's own handle, on that method alone.
                } else if (!k.isHidden() || !k.getName().contains("$$Lambda")) {
                    return handle || !stepped(k);
                }
            }
            return false;
        });
    }

    /** Whether a class is the program's or a copy, stepped inside: a stand-in is outside, as the JDK is. */
    static boolean stepped(Class<?> k) {
        String name = Program.definedName(k).replace('.', '/');
        return Program.loaderOf(k) instanceof Program.Loader loader
                && ClassFacts.isGuest(name)
                && !(name.startsWith(Program.SURROGATE) && Program.replaced(name.substring(Program.SURROGATE.length())))
                && loader.program().view(name).steppedInside();
    }
}
