package nz.rd.determino.internal.hostbridge;

import java.security.SecureRandom;
import java.security.SecureRandomSpi;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Called from JDK code that determino's host agent rewrites (see {@code HostAgent}): the JDK's
 * TLS reading the clocks (session times, and a ticket key id seeded from {@code nanoTime}), the JDK's default {@code SecureRandom},
 * and its default time zone and locale. On a guest thread these
 * answer from the sandbox (its virtual clock, its seeded random stream); on any other thread they
 * answer as the JDK would have.
 *
 * <p>Loaded by the bootstrap class loader (the agent defines it there), so that
 * {@code java.base} can call it. Determino sets {@link #clock}, {@link #nanos}, {@link #random}, {@link #zone},
 * {@link #locale} and {@link #realIoCheck}; this class knows nothing else about determino.
 */
public final class HostBridge {
    private HostBridge() {}

    /** The current guest thread's wall clock in millis, or {@code Long.MIN_VALUE} off guest threads. */
    public static volatile LongSupplier clock;

    /** The current guest thread's {@code System.nanoTime()}, or {@code Long.MIN_VALUE} off guest threads. */
    public static volatile LongSupplier nanos;

    /** The current guest thread's sandbox's SecureRandom, or null off guest threads. */
    public static volatile Supplier<SecureRandom> random;

    /** The current guest thread's run's default time zone, or null off guest threads. */
    public static volatile Supplier<java.util.TimeZone> zone;

    /** The current guest thread's run's default locale for a category (null: the default one), or null off guest threads. */
    public static volatile java.util.function.Function<java.util.Locale.Category, java.util.Locale> locale;

    /**
     * Called by rewritten JDK code just before a native method that touches the outside world (see
     * {@code JdkNatives}): its kind and name. Determino checks whether a guest thread got there, and may throw.
     */
    public static volatile java.util.function.BiConsumer<String, String> realIoCheck;

    /**
     * The run's side of the locks the JDK's java.io code takes ({@code IoLocks}): a stream or an
     * {@code InternalLock} made, a lock about to be taken, a lock let go. Each does nothing off a run's threads.
     */
    public static volatile java.util.function.Consumer<Object> ioMade, ioLock, ioUnlock;

    /** At the end of the constructors of java.io's streams and of {@code InternalLock}. */
    public static void ioMade(Object o) {
        java.util.function.Consumer<Object> h = ioMade;
        if (h != null && IN_IO.get() == null) {
            IN_IO.set(Boolean.TRUE);
            try {
                h.accept(o);
            } finally {
                IN_IO.remove();
            }
        }
    }

    /** Before the JDK's java.io code takes a lock: an {@code InternalLock}'s, or a monitor. */
    public static void ioLock(Object o) {
        java.util.function.Consumer<Object> h = ioLock;
        if (h != null && IN_IO.get() == null) {
            IN_IO.set(Boolean.TRUE);
            try {
                h.accept(o);
            } finally {
                IN_IO.remove();
            }
        }
    }

    /** After the JDK's java.io code lets a lock go. */
    public static void ioUnlock(Object o) {
        java.util.function.Consumer<Object> h = ioUnlock;
        if (h != null && IN_IO.get() == null) {
            IN_IO.set(Boolean.TRUE);
            try {
                h.accept(o);
            } finally {
                IN_IO.remove();
            }
        }
    }

    /**
     * Whether this thread is in one of the io hooks: the streams and locks the hooks' own code makes and takes (the
     * run's machinery, loading its classes) aren't seen, and can't recurse.
     */
    private static final ThreadLocal<Boolean> IN_IO = new ThreadLocal<>();

    /**
     * {@code c.getPackageName()} where the JDK's java.text code asks whether a format is one of its own package's
     * (HostAgent's {@code PACKAGE_CHECKERS}): the package of a class the boot loader defined, and none for any other. A
     * run's copy of a JDK class shows the JDK's package but isn't in it, and can't override its package-private
     * methods; no other class outside the boot loader can be in a {@code java.} package, so for them the answer is
     * the same.
     */
    public static String jdkPackageName(Class<?> c) {
        return c.getClassLoader() == null ? c.getPackageName() : "";
    }

    /** Inserted in front of each call to a trapped native method. */
    public static void realIo(String kind, String what) {
        java.util.function.BiConsumer<String, String> h = realIoCheck;
        if (h != null && IN_CHECK.get() == null) {
            // The check itself may load classes (real file reads): those aren't checked.
            IN_CHECK.set(Boolean.TRUE);
            try {
                h.accept(kind, what);
            } finally {
                IN_CHECK.remove();
            }
        }
    }

    private static final ThreadLocal<Boolean> IN_CHECK = new ThreadLocal<>();

    /** Replaces {@code System.currentTimeMillis()} in rewritten JDK code. */
    public static long currentTimeMillis() {
        LongSupplier c = clock;
        if (c != null) {
            long t = c.getAsLong();
            if (t != Long.MIN_VALUE) {
                return t;
            }
        }
        return System.currentTimeMillis();
    }

    /** Replaces {@code System.nanoTime()} in rewritten JDK code. */
    public static long nanoTime() {
        LongSupplier c = nanos;
        if (c != null) {
            long t = c.getAsLong();
            if (t != Long.MIN_VALUE) {
                return t;
            }
        }
        return System.nanoTime();
    }

    /** What {@code TimeZone.getDefaultRef()} returns: the run's on a guest thread, else the JDK's. */
    public static java.util.TimeZone timeZone(java.util.TimeZone real) {
        Supplier<java.util.TimeZone> z = zone;
        java.util.TimeZone guest = z == null ? null : z.get();
        return guest != null ? guest : real;
    }

    /** The connection a {@code file:} or {@code jar:} URL's handler is to give, for the one the JDK made. */
    public static volatile java.util.function.UnaryOperator<java.net.URLConnection> connections;

    /** What the JDK's {@code file:} and {@code jar:} URL handlers return. */
    public static java.net.URLConnection connection(java.net.URLConnection made) {
        java.util.function.UnaryOperator<java.net.URLConnection> h = connections;
        return h == null ? made : h.apply(made);
    }

    /** Whether a class loader's classes see a class that shows a name which that loader finds another class by. */
    public static volatile java.util.function.BiPredicate<Class<?>, ClassLoader> copyVisible;

    public static boolean copyVisible(Class<?> type, Class<?> from) {
        return from != null && copyVisibleTo(from.getClassLoader(), type);
    }

    public static boolean copyVisibleTo(ClassLoader from, Class<?> type) {
        java.util.function.BiPredicate<Class<?>, ClassLoader> h = copyVisible;
        return h != null && h.test(type, from);
    }

    /** Told of each URL a {@code URLClassLoader} is about to look in. */
    public static volatile java.util.function.Consumer<java.net.URL> loaderUrls;

    public static void loaderUrl(java.net.URL url) {
        java.util.function.Consumer<java.net.URL> h = loaderUrls;
        if (h != null) {
            h.accept(url);
        }
    }

    // ---- A run's paths are POSIX's, on a host whose aren't (Windows) ----
    //
    // A run is a POSIX machine (file.separator "/", user.dir /home/guest). On Linux and macOS java.io.File is the
    // JDK's UnixFileSystem already. On Windows determino's agent rewrites java.io.WinNTFileSystem's path methods to
    // ask here first, java.io.File's reads of its separators, and FileSystems.getDefault(): on a run's thread they
    // answer as UnixFileSystem and a POSIX java.nio.file would; off one, as the JDK does. Disk access isn't here: a
    // run's files are the sandbox's (FilesRt), and the JDK's natives behind them are trapped.

    /** Whether the current thread is a run's on a host whose paths aren't POSIX. Null: never (Linux, macOS). */
    public static volatile BooleanSupplier posixPaths;

    /** The current run's working directory ({@code user.dir}), absolute. */
    public static volatile Supplier<String> runUserDir;

    /** A run's default {@code java.nio.file} file system: POSIX paths onto the run's files. */
    public static volatile Supplier<java.nio.file.FileSystem> runFileSystem;

    /** Whether java.io.File and FileSystems answer as POSIX's here: a run's thread, on Windows. */
    public static boolean posix() {
        BooleanSupplier s = posixPaths;
        return s != null && s.getAsBoolean();
    }

    /**
     * Whether a path is the host's own, on Windows: a drive ({@code C:\x}, {@code C:/x}, a URI's {@code /C:/x}), a
     * UNC or device path ({@code \\host\share}), or any backslash. The JDK's own code on a run's thread (its class
     * loaders reading the class path, the jar files under it) works on such paths, and keeps Windows' rules for
     * them; a run's own paths are POSIX's, and a run, a POSIX machine, has none of these.
     */
    public static boolean hostPath(Object o) {
        String p = o instanceof String s
                ? s
                : o instanceof java.io.File f ? f.getPath() : o instanceof java.net.URI u ? u.getPath() : null;
        if (p == null) {
            return false;
        }
        if (p.indexOf('\\') >= 0) {
            return true;
        }
        int at = p.startsWith("/") ? 1 : 0;
        return p.length() >= at + 2 && p.charAt(at + 1) == ':' && Character.isLetter(p.charAt(at));
    }

    /** Whether POSIX's rules apply to this path here: on a run's thread on Windows, and not one of the host's. */
    public static boolean posixFor(Object path) {
        return posix() && !hostPath(path);
    }

    /** {@code File.separatorChar}, read by java.io.File's code about {@code path}: '/' for a run's path. */
    public static char fileSeparatorChar(char real, Object path) {
        return posixFor(path) ? '/' : real;
    }

    /** {@code File.separator}. */
    public static String fileSeparator(String real, Object path) {
        return posixFor(path) ? "/" : real;
    }

    /** {@code File.pathSeparatorChar}: ':' for a run's path. */
    public static char filePathSeparatorChar(char real, Object path) {
        return posixFor(path) ? ':' : real;
    }

    /** {@code File.pathSeparator}. */
    public static String filePathSeparator(String real, Object path) {
        return posixFor(path) ? ":" : real;
    }

    /** {@code FileSystems.getDefault()} on a run's thread here: the run's; null elsewhere (the JDK's own). */
    public static java.nio.file.FileSystem runDefaultFileSystem() {
        Supplier<java.nio.file.FileSystem> s = runFileSystem;
        return s != null && posix() ? s.get() : null;
    }

    /**
     * The default file system as {@code Path.toFile()} compares it with a path's: on a run's thread, a host path's
     * own file system (the host's), so the host's paths the JDK's code meets there still become Files.
     */
    public static java.nio.file.FileSystem defaultFor(java.nio.file.FileSystem dflt, Object path) {
        if (path instanceof java.nio.file.Path p && posix() && hostPath(p.toString())) {
            return p.getFileSystem();
        }
        return dflt;
    }

    // java.io.FileSystem's path methods as UnixFileSystem has them, for WinNTFileSystem's on a run's thread. Each is
    // named posix_ and the method's name, with its descriptor less the receiver: the agent finds them that way.

    public static char posix_getSeparator() {
        return '/';
    }

    public static char posix_getPathSeparator() {
        return ':';
    }

    /** No doubled slashes, and no trailing one but the root's. */
    public static String posix_normalize(String path) {
        int n = path.length();
        StringBuilder sb = null;
        char prev = 0;
        for (int i = 0; i < n; i++) {
            char c = path.charAt(i);
            if (c == '/' && prev == '/') {
                if (sb == null) {
                    sb = new StringBuilder(n).append(path, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
            prev = c;
        }
        String p = sb == null ? path : sb.toString();
        return p.length() > 1 && p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
    }

    public static int posix_prefixLength(String path) {
        return !path.isEmpty() && path.charAt(0) == '/' ? 1 : 0;
    }

    public static String posix_resolve(String parent, String child) {
        if (child.isEmpty()) {
            return parent;
        }
        if (child.charAt(0) == '/') {
            return parent.equals("/") ? child : parent + child;
        }
        return parent.equals("/") ? parent + child : parent + '/' + child;
    }

    public static String posix_getDefaultParent() {
        return "/";
    }

    public static String posix_fromURIPath(String path) {
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    public static boolean posix_isAbsolute(java.io.File f) {
        return f.getPath().startsWith("/");
    }

    public static boolean posix_isInvalid(java.io.File f) {
        return f.getPath().indexOf('\u0000') >= 0;
    }

    /** Absolute: against the run's working directory. */
    public static String posix_resolve(java.io.File f) {
        if (posix_isAbsolute(f)) {
            return f.getPath();
        }
        Supplier<String> d = runUserDir;
        return posix_resolve(d == null ? "/" : d.get(), f.getPath());
    }

    /** A run's disk has no links: the path made absolute, "." and ".." taken away by name. */
    public static String posix_canonicalize(String path) {
        java.util.ArrayDeque<String> names = new java.util.ArrayDeque<>();
        for (String name : path.split("/")) {
            if (name.isEmpty() || name.equals(".")) {
                continue;
            }
            if (name.equals("..")) {
                names.pollLast();
            } else {
                names.addLast(name);
            }
        }
        return "/" + String.join("/", names);
    }

    public static int posix_compare(java.io.File a, java.io.File b) {
        return a.getPath().compareTo(b.getPath());
    }

    public static int posix_hashCode(java.io.File f) {
        return f.getPath().hashCode() ^ 1234321;
    }

    public static java.io.File[] posix_listRoots() {
        return new java.io.File[] {new java.io.File("/")};
    }

    /** The current guest thread's run's line separator, or null off guest threads. */
    public static volatile Supplier<String> lineSeparatorOfRun;

    /** Whether the current thread is one of a run's: the agent's {@code ImageIO} hook asks. */
    public static volatile BooleanSupplier inRun;

    /** Names a lambda's hidden class for the run (the agent's hook in the JDK's lambda factory); null off a run. */
    public static volatile java.util.function.UnaryOperator<Class<?>> lambdaNamer;

    /**
     * What {@code Object.toString()} says of an object on a run's thread (the agent's hook in {@code java.lang.Object}):
     * the class's name and the run's identity hash, which {@code hashCode()} gives there too. Off a run's thread,
     * the JDK's own string.
     */
    public static volatile java.util.function.BiFunction<Object, String, String> identityString;

    /** What {@code Object.toString()} returns: the run's on a guest thread, else the JDK's {@code real}. */
    public static String identityToString(String real, Object o) {
        java.util.function.BiFunction<Object, String, String> f = identityString;
        return f == null ? real : f.apply(o, real);
    }

    /** The run's identity hash of an object on a run's thread ({@code Module.toString} asks); null off a run. */
    public static volatile java.util.function.ToIntFunction<Object> identityHash;

    /** Replaces {@code System.identityHashCode(o)} in rewritten JDK code: the run's on a guest thread, else the JVM's. */
    public static int identityHashCode(Object o) {
        java.util.function.ToIntFunction<Object> f = identityHash;
        return f == null ? System.identityHashCode(o) : f.applyAsInt(o);
    }

    /** The class the JDK's lambda factory made, as the run names it; the same class, whatever it is called. */
    public static Class<?> lambdaClass(Class<?> c) {
        java.util.function.UnaryOperator<Class<?>> n = lambdaNamer;
        return n == null ? c : n.apply(c);
    }

    /**
     * The DNS servers, and the domains to search, of a run's machine: none, as on one whose {@code /etc/resolv.conf} is
     * empty. Null outside a run: the host's.
     */
    public static java.util.List<String> dnsServers() {
        return inRun != null && inRun.getAsBoolean() ? new java.util.ArrayList<>() : null;
    }

    /**
     * What {@code ImageIO.getUseCache()} says on a run's thread: false, as the JDK's cache is a file in the host's
     * temporary directory, which a run's streams must not touch. Off a run's thread, the JDK's own answer.
     */
    public static boolean imageIOUseCache() {
        BooleanSupplier s = inRun;
        return s != null && s.getAsBoolean();
    }

    /** What {@code System.lineSeparator()} returns: the run's on a guest thread, else the JVM's. */
    public static String lineSeparator(String real) {
        Supplier<String> l = lineSeparatorOfRun;
        String guest = l == null ? null : l.get();
        return guest != null ? guest : real;
    }

    /** What {@code Locale.getDefault()} and {@code getDefault(category)} return: the run's on a guest thread, else the JDK's. */
    public static java.util.Locale locale(java.util.Locale real, java.util.Locale.Category category) {
        java.util.function.Function<java.util.Locale.Category, java.util.Locale> l = locale;
        java.util.Locale guest = l == null ? null : l.apply(category);
        return guest != null ? guest : real;
    }

    /** Wraps the JDK's default SecureRandom: each draw goes to the sandbox on a guest thread. */
    public static SecureRandom secureRandom(SecureRandom real) {
        return real instanceof Dispatching ? real : new Dispatching(real);
    }

    static SecureRandom target(SecureRandom real) {
        Supplier<SecureRandom> r = random;
        SecureRandom guest = r == null ? null : r.get();
        return guest != null ? guest : real;
    }

    static final class Dispatching extends SecureRandom {
        private static final long serialVersionUID = 1L;
        private final SecureRandom real;

        Dispatching(SecureRandom real) {
            super(new Spi(real), real.getProvider());
            this.real = real;
        }

        @Override
        public String getAlgorithm() {
            return real.getAlgorithm();
        }
    }

    static final class Spi extends SecureRandomSpi {
        private static final long serialVersionUID = 1L;
        private final SecureRandom real;

        Spi(SecureRandom real) {
            this.real = real;
        }

        @Override
        protected void engineSetSeed(byte[] seed) {
            target(real).setSeed(seed);
        }

        @Override
        protected void engineNextBytes(byte[] bytes) {
            target(real).nextBytes(bytes);
        }

        @Override
        protected byte[] engineGenerateSeed(int numBytes) {
            return target(real).generateSeed(numBytes);
        }
    }
}
