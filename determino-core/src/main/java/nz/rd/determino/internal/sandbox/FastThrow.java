package nz.rd.determino.internal.sandbox;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tells the user of an exception that depends on what HotSpot has compiled. A method that throws one of {@link #KINDS} often
 * is compiled to throw one that the JVM made beforehand, the same each time, with no message and no stack trace. What a program
 * then sees isn't what it saw in an earlier run of the same JVM, and a running JVM can't be told not to.
 */
final class FastThrow {
    private static final Set<Class<?>> KINDS = Set.of(
            NullPointerException.class,
            ArithmeticException.class,
            ArrayIndexOutOfBoundsException.class,
            ArrayStoreException.class,
            ClassCastException.class);

    private static final AtomicBoolean TOLD = new AtomicBoolean();

    private FastThrow() {}

    /** A handler of the program's, or the end of a thread, has {@code t}: says so, once in this JVM, if it is one of those. */
    static void check(Throwable t) {
        if (KINDS.contains(t.getClass()) && madeBeforehand(t) && TOLD.compareAndSet(false, true)) {
            String kind = t.getClass().getSimpleName();
            System.err.println("determino: the program got " + (kind.startsWith("A") ? "an " : "a ") + kind
                    + " without a message or a stack trace, as the JVM throws once it has compiled code that throws it often."
                    + " What the program sees of one can now differ between runs in this JVM, and from a replay's."
                    + " Start the JVM with -XX:-OmitStackTraceInFastThrow, beside -XX:+EnableDynamicAgentLoading.");
        }
    }

    /** No constructor ran for the JVM's own. One the program made has a stack trace, if an empty one, as these classes always set it. */
    private static boolean madeBeforehand(Throwable t) {
        return Threads.STACK_TRACE.getVolatile(t) == null;
    }
}
