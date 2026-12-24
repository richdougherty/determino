package nz.rd.determino.internal.sandbox;

import nz.rd.determino.RealIo;
import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.jdk.JdkClasses;

/**
 * What the JDK's own code, which isn't rewritten, asks on a run's thread through HostAgent's bridge: the virtual clock,
 * the run's SecureRandom, the run's locks on java.io streams, and the run's real I/O policy. Off a run's threads, the
 * host's answer or null.
 */
public final class HostRt {
    private HostRt() {}

    /** The virtual clock, read without a step (the JDK's TLS code holds its own locks): MIN_VALUE off a run. */
    public static long hostMillis() {
        Ctx c = Engine.current();
        return c == null || Machine.of(c) == null
                ? Long.MIN_VALUE
                : TimeRt.EPOCH_MILLIS + c.engine().now() / 1_000_000;
    }

    public static long hostNanos() {
        Ctx c = Engine.current();
        return c == null || Machine.of(c) == null ? Long.MIN_VALUE : c.engine().now();
    }

    /**
     * {@code Object.toString()} on a run's thread (the agent's hook in {@code java.lang.Object}): the class's name and
     * the run's identity hash, which the object's {@code hashCode()} gives the run too. Off a run's thread, the JDK's
     * own string.
     */
    public static String identityString(Object o, String real) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        if (m == null || OWN_HASH.get(o.getClass())) {
            return real; // Object.toString asked the class's own hashCode, as on a JVM: the JDK's string stands.
        }
        return o.getClass().getName() + "@" + Integer.toHexString(m.names.identityHash(c, o));
    }

    /** Whether a class has a hashCode of its own, which Object.toString prints instead of the identity hash. */
    private static final ClassValue<Boolean> OWN_HASH = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (SeedsRt.hashesByIdentity(type)) {
                return false; // Also a ScopedValue, though it has one.
            }
            for (Class<?> k = type; k != null && k != Object.class; k = k.getSuperclass()) {
                try {
                    k.getDeclaredMethod("hashCode");
                    return true;
                } catch (NoSuchMethodException e) {
                    // Not declared here: its superclass's, if any.
                }
            }
            return false;
        }
    };

    /** {@code System.identityHashCode(o)} in the JDK's code, on a run's thread: the run's, else the JVM's. */
    public static int hostIdentityHashCode(Object o) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        return m == null ? System.identityHashCode(o) : m.names.identityHash(c, o);
    }

    /** Whether this thread is doing the sandbox's own work ({@link #ioHidden}). */
    private static final ThreadLocal<Boolean> IO_HIDDEN = new ThreadLocal<>();

    /**
     * The sandbox's own work begins on this thread (loading a run's class): until {@link #ioShown}, the streams and
     * locks it makes and takes aren't the run's. A class's bytes are read once per program, so what reading them did
     * would otherwise be part of the first run and of no later one.
     *
     * <p>Kept here, not in {@code HostBridge}: the JDK calls the boot loader's copy of that, and determino's own code
     * may have another, if it used the class before the agent put it there or if its loader asks itself first.
     *
     * @return what to give {@link #ioShown}
     */
    static boolean ioHidden() {
        if (IO_HIDDEN.get() != null) {
            return false;
        }
        IO_HIDDEN.set(Boolean.TRUE);
        return true;
    }

    /** Whether this thread is making a {@code JarFile} of a jar of the class path ({@link FilesRt#openingJar}). */
    private static final ThreadLocal<Boolean> OPENS_JAR = new ThreadLocal<>();

    static void opensJar(boolean opens) {
        if (opens) {
            OPENS_JAR.set(Boolean.TRUE);
        } else {
            OPENS_JAR.remove();
        }
    }

    public static boolean opensClassPathJar() {
        return OPENS_JAR.get() != null;
    }

    /** Whether the sandbox is at its own work on this thread ({@link #ioHidden}). */
    static boolean ioIsHidden() {
        return IO_HIDDEN.get() != null;
    }

    /** The end of what {@link #ioHidden} began. */
    static void ioShown(boolean hidden) {
        if (hidden) {
            IO_HIDDEN.remove();
        }
    }

    /** A java.io stream or an {@code InternalLock} made (HostAgent's bridge): on a run's thread, the run's own. */
    public static void ioLockMade(Object o) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        if (m != null && IO_HIDDEN.get() == null && !inJdkInitialiser()) {
            m.monitors.madeByRun(o);
        }
    }

    /**
     * Whether a JDK class is being initialised, nearer on the stack than any code of the run's. That happens once per
     * JVM, on whichever thread uses the class first ({@code Currency} reads its table): were its streams the run's, a
     * run would take their locks or not by what the JVM did before it.
     */
    private static boolean inJdkInitialiser() {
        return JDK_FRAMES.walk(frames -> frames.takeWhile(f -> hostsOwn(f.getDeclaringClass()))
                .anyMatch(f -> f.getMethodName().equals("<clinit>") && JdkClasses.isJdk(f.getDeclaringClass())));
    }

    private static final StackWalker JDK_FRAMES = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** The JDK's own class or determino's: not one a run's loader defined, or a loader of the program's. */
    private static boolean hostsOwn(Class<?> c) {
        return JdkClasses.isJdk(c) || c.getClassLoader() == HostRt.class.getClassLoader();
    }

    /** The JDK's java.io code about to lock {@code o} (HostAgent's bridge): the run's lock first, if it is the run's. */
    public static void ioLock(Object o) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        if (m != null && IO_HIDDEN.get() == null && m.monitors.isRunsOwn(o)) {
            m.monitors.hostEnter(c, o);
        }
    }

    /** The JDK's java.io code has let {@code o}'s lock go: the run's, after it. */
    public static void ioUnlock(Object o) {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        if (m != null && IO_HIDDEN.get() == null && m.monitors.isRunsOwn(o)) {
            m.monitors.hostExit(c, o);
        }
    }

    /** Whether the host has a file at {@code path}: determino's own question, which the real I/O guard lets by. */
    static boolean hasFile(String path) {
        java.nio.file.Path file = RunFileSystem.hostFile(path);
        return file != null && java.nio.file.Files.exists(file);
    }

    /** The run's real I/O policy on a run's thread (see {@link RealIo}); null elsewhere. */
    public static RealIo realIo() {
        Ctx c = Engine.current();
        Machine m = c == null ? null : Machine.of(c);
        return m == null ? null : m.config.jvm().realIo();
    }

    /** The current run's thread's name, or null off a run's threads. */
    public static String runThreadName() {
        Ctx c = Engine.current();
        return c == null || Machine.of(c) == null ? null : c.name();
    }

    /** Ends the run {@code UNSUPPORTED}: a run's thread reached real I/O its {@link RealIo} fails on. Never returns. */
    public static void realIoFailed(String what) {
        Ctx c = Engine.current();
        Machine.of(c).unsupported(c, what);
    }

    /** The JDK's default SecureRandom on a run's thread: the run's, one for the run. */
    public static java.security.SecureRandom hostSecureRandom() {
        Ctx c = Engine.current();
        if (c == null || Machine.of(c) == null) {
            return null;
        }
        return Machine.of(c).seeds.hostSecureRandom();
    }
}
