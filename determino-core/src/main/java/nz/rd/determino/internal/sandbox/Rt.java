package nz.rd.determino.internal.sandbox;

import java.util.List;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;

/**
 * What the hook classes share. Rewritten code calls static hooks, grouped by subject ({@link MemoryRt},
 * {@link MonitorsRt}, {@link ThreadsRt} and the others in {@link #HOOKS}); each finds the run it is in from the thread
 * it is on ({@link #ctx}). Here too: the end of a run at something the sandbox has no model of, and the JDK's trusted
 * lookup.
 */
public final class Rt {
    private Rt() {}

    /**
     * The hook classes, this one among them. {@code FilesRt}, {@code SocketsRt}, {@code SystemRt} and {@code GuestRt},
     * the run's versions of whole APIs, aren't counted here.
     */
    static final List<Class<?>> HOOKS = List.of(
            Rt.class,
            MemoryRt.class,
            MonitorsRt.class,
            ThreadsRt.class,
            ParkingRt.class,
            TimeRt.class,
            AtomicsRt.class,
            HandlesRt.class,
            UnsafeRt.class,
            ClassesRt.class,
            LinkageRt.class,
            CommonPoolRt.class,
            HeapRt.class,
            FaultsRt.class,
            LoopsRt.class,
            JdkCallsRt.class,
            CrossingsRt.class,
            HostRt.class,
            SeedsRt.class,
            SeamsRt.class,
            ProcessRt.class);

    /** Whether a class, by its binary name (as a stack frame gives it), is one of {@link #HOOKS}. */
    public static boolean isHook(String className) {
        for (Class<?> c : HOOKS) {
            if (c.getName().equals(className)) {
                return true;
            }
        }
        return false;
    }

    /** The run the calling thread is in; on a thread no run started, the run ends ({@link #escaped}). */
    static Ctx ctx() {
        Ctx c = Engine.current();
        if (c == null) {
            escaped();
        }
        return c;
    }

    /**
     * Guest code on a thread no run started (a JDK pool's own thread running a guest task): the run its classes
     * belong to ends, saying so, and the code goes no further.
     */
    private static void escaped() {
        String message =
                "Guest code is running on thread \"" + Thread.currentThread().getName()
                        + "\", which the run didn't start: a JDK pool left outside (an executor's, CompletableFuture's"
                        + " common pool) runs the program's tasks on threads of its own. Bring the JDK's concurrency classes"
                        + " inside as a package: treat(Treatment." + nz.rd.determino.Treatment.UNDER_TEST
                        + ", \"java.util.concurrent.**\")";
        Walks.walk(frames -> frames.filter(f -> Program.loaderOf(f.getDeclaringClass()) instanceof Program.Loader)
                        .findFirst())
                .ifPresent(f -> {
                    Machine m = ((Program.Loader) f.getDeclaringClass().getClassLoader()).machine;
                    if (m != null) {
                        m.escaped(
                                Thread.currentThread(),
                                f.getClassName() + "." + f.getMethodName() + ":" + f.getLineNumber());
                    }
                });
        throw new IllegalStateException(message);
    }

    /** Whether the run this thread belongs to has ended (or it belongs to none): its threads are unwinding. */
    public static boolean over() {
        Ctx c = Engine.current();
        return c == null || c.engine().over();
    }

    /**
     * {@code Throwable.getStackTrace}, {@code printStackTrace}: the program's view of the stack first
     * ({@link Threads#throwableView}), as the JDK's methods then print what the throwable holds.
     */
    public static void throwableStack(Throwable t, boolean wholeChain) {
        Threads.throwableView(t, wholeChain);
    }

    /**
     * {@code Throwable.printStackTrace()}: to the {@code System.err} that the program set, if it did. A class's own is
     * called as it is.
     */
    public static void printStackTrace(Throwable t) {
        if (t == null) { // As the JVM says it of the program's call, not of one in here.
            Ctx c = Engine.current();
            throw c == null ? new NullPointerException() : Machine.of(c).nulls().call("printStackTrace", "()V");
        }
        Threads.throwableView(t, true);
        java.io.PrintStream err = JvmGlobals.programsErr();
        if (err != null && printsAsThrowable(t.getClass())) {
            t.printStackTrace(err); // What Throwable's own does, with the System.err it would find.
        } else {
            t.printStackTrace();
        }
    }

    private static boolean printsAsThrowable(Class<?> c) {
        try {
            return c.getMethod("printStackTrace").getDeclaringClass() == Throwable.class;
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e); // It is Throwable's, and public.
        }
    }

    /** In front of something a surrogate class does that the sandbox has no model of: fails the run, saying what. */
    public static void unsupported(String what) {
        Ctx c = Engine.current();
        if (c == null) {
            escaped();
        }
        Machine.of(c).unsupported(c, what);
        throw new UnsupportedOperationException(what); // Not reached: the run has ended.
    }

    /** The JDK's own lookup, or null if the JVM wouldn't give it ({@link #trusted} refuses then). */
    static final java.lang.invoke.MethodHandles.Lookup TRUSTED = trustedLookup();

    /** The JDK's own lookup, that may reach anything. */
    public static java.lang.invoke.MethodHandles.Lookup trustedLookup() {
        return nz.rd.determino.internal.host.HostUnsafe.TRUSTED;
    }

    /** The JVM's trusted lookup, for the machine's own access to JDK internals (a buffer's address). */
    static java.lang.invoke.MethodHandles.Lookup trusted() {
        if (TRUSTED == null) {
            throw new IllegalStateException("no trusted lookup");
        }
        return TRUSTED;
    }
}
