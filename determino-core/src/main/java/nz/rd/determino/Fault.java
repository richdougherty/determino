package nz.rd.determino;

/**
 * A kind of {@code Throwable} the sandbox can inject (see
 * {@link nz.rd.determino.Sandbox#faults}), each at the places the JVM could really
 * throw it. Code that survives them keeps its invariants when it fails: locks released, state not
 * half-updated, no message lost.
 */
public enum Fault {
    /** {@code OutOfMemoryError} at an allocation: {@code new}, or a new array. */
    OUT_OF_MEMORY,
    /** {@code StackOverflowError} on entering a method. */
    STACK_OVERFLOW,
    /**
     * {@code InternalError}, standing in for any asynchronous VM error, at any scheduling point
     * (field and array accesses): between any two steps of a thread.
     */
    INTERNAL_ERROR,
    /**
     * {@code OutOfMemoryError: unable to create native thread} from {@code Thread.start}: the
     * process's thread limit, or memory for stacks. The thread is never started.
     */
    THREAD_START,
    /**
     * A static initialiser that throws (as one might on a missing resource or an
     * {@code OutOfMemoryError}): the first use of the class gets {@code ExceptionInInitializerError},
     * and every later use {@code NoClassDefFoundError}. The JVM does that part itself.
     */
    CLASS_INIT;

    /** What a failing static initialiser throws; the JVM wraps it in {@code ExceptionInInitializerError}. */
    public static final class InjectedInitFailure extends Error {
        /** Made by the sandbox. */
        public InjectedInitFailure() {
            super("static initialiser failed (injected by determino)");
        }
    }
}
