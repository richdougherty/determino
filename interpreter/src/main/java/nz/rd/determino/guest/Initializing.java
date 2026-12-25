package nz.rd.determino.guest;

/**
 * What a JVM does around a class's initializer, as frames on the initializing thread's stack: the machine pushes them.
 * They are left out of stack traces.
 */
public final class Initializing {
    private Initializing() {}

    /**
     * Before a class's own initializer: its superclass's, then its superinterfaces' (JVMS 5.5, step 7), each to its end,
     * whichever thread runs it. If one fails, that is thrown here, and the class has failed too.
     */
    static void supers(Class<?> c) {
        supers0(c);
    }

    private static native void supers0(Class<?> c);

    /** A use of a class whose initializer failed before. {@code what} describes that failure; null if {@code why} is the cause made here at an earlier use. */
    static void refuse(Class<?> c, String name, String what, Throwable why) {
        Throwable cause = why;
        if (what != null) {
            cause = new ExceptionInInitializerError(what);
            cause.setStackTrace(why.getStackTrace());
            keep0(c, cause);
        }
        NoClassDefFoundError e = new NoClassDefFoundError("Could not initialize class ".concat(name));
        e.initCause(cause);
        throw e;
    }

    private static native void keep0(Class<?> c, Throwable cause);
}
