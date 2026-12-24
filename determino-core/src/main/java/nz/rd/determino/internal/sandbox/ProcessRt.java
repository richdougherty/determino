package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;

/**
 * Hooks for the program's process, which is its node's: {@code System.exit}, {@code Runtime.halt} and shutdown hooks
 * ({@link Nodes}), and {@code System.out} ({@link Output}).
 */
public final class ProcessRt {
    private ProcessRt() {}

    /** {@code System.exit}, {@code Runtime.exit}, {@code Runtime.halt}: never the host's. */
    @InsteadOf(value = "java.lang.System.exit", in = InsteadOf.Code.ALL)
    public static void exit(int status) {
        Ctx c = ctx();
        Machine.of(c).world.nodes.exit(c, status);
    }

    /** {@code Runtime.halt}: the process ends at once, its shutdown hooks not run. */
    @InsteadOf(value = "java.lang.Runtime#halt", in = InsteadOf.Code.ALL)
    public static void runtimeHalt(Runtime r, int status) {
        Ctx c = ctx();
        Machine.of(c).world.nodes.halt(c, status);
    }

    @InsteadOf(value = "java.lang.Runtime#addShutdownHook", in = InsteadOf.Code.ALL)
    public static void addShutdownHook(Runtime r, Thread hook) {
        Ctx c = ctx();
        Machine.of(c).world.nodes.addShutdownHook(c, hook);
    }

    @InsteadOf(value = "java.lang.Runtime#removeShutdownHook", in = InsteadOf.Code.ALL)
    public static boolean removeShutdownHook(Runtime r, Thread hook) {
        Ctx c = ctx();
        return Machine.of(c).world.nodes.removeShutdownHook(c, hook);
    }

    @InsteadOf(value = "java.lang.Runtime#exit", in = InsteadOf.Code.ALL)
    public static void runtimeExit(Runtime r, int status) {
        exit(status);
    }

    /**
     * Before {@code System.load}: a file that neither the run's disk nor the host's has is no library, as on any JVM (Tomcat
     * looks for its own in {@code catalina.home}, and goes on without). One that is there is real native code, and what
     * {@code RealIo} says of that holds.
     */
    public static void libraryFile(String path) {
        if (path != null
                && new java.io.File(path).isAbsolute()
                && !FilesRt.file_exists(new java.io.File(path))
                && !HostRt.hasFile(path)) {
            throw new UnsatisfiedLinkError("Can't load library: " + path);
        }
    }

    /** Before {@code System.loadLibrary}: the same for a library's name, where the JVM would look for it. */
    public static void library(String name) {
        if (name == null || name.indexOf('/') >= 0) {
            return; // The JDK's own answer.
        }
        String file = System.mapLibraryName(name);
        String path = SystemRt.propertyNow("java.library.path", "");
        String home = System.getProperty("java.home");
        java.util.List<String> hosts = new java.util.ArrayList<>(java.util.List.of(path.split(":")));
        hosts.addAll(
                java.util.List.of(System.getProperty("java.library.path", "").split(java.io.File.pathSeparator)));
        hosts.add(home + "/lib");
        hosts.add(home + "/bin"); // Where Windows' JDK has its own.
        for (String dir : hosts) {
            if (!dir.isEmpty() && HostRt.hasFile(dir + "/" + file)) {
                return;
            }
        }
        for (String dir : path.split(":")) {
            if (!dir.isEmpty() && FilesRt.file_exists(new java.io.File(dir, file))) {
                return;
            }
        }
        Class<?> caller = WALKER.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .filter(c -> c != ProcessRt.class)
                .findFirst()
                .orElse(ProcessRt.class));
        if (!findsLibraries(caller.getClassLoader())) {
            throw new UnsatisfiedLinkError("no " + name + " in java.library.path: " + path);
        }
    }

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** Whether a class loader of the program's says itself where a library is ({@code ClassLoader.findLibrary}). */
    private static boolean findsLibraries(ClassLoader loader) {
        for (Class<?> c = loader == null ? null : loader.getClass(); c != null && c != ClassLoader.class; ) {
            try {
                c.getDeclaredMethod("findLibrary", String.class);
                return true;
            } catch (NoSuchMethodException e) {
                c = c.getSuperclass();
            }
        }
        return false;
    }

    /** {@code System.out} where {@code java.io.PrintStream} is inside: the run's own one, of the class inside. */
    public static Object outInside() {
        Ctx c = ctx();
        return Machine.of(c).output.outInside(c);
    }

    public static java.io.PrintStream out() {
        Ctx c = ctx();
        return Machine.of(c).output.out(c);
    }
}
