package nz.rd.determino.internal.jdk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import nz.rd.determino.internal.scope.Scope;
import nz.rd.determino.internal.scope.ScopeKey;
import nz.rd.determino.internal.scope.ScopeTable;

/**
 * What the release knows of each JDK class, in one table: its {@link Kind}, its stand-in, and its audits.
 *
 * <p>Each line of {@link #TABLE} names classes as a {@link Scope} does ({@code pkg.**}, {@code pkg.*},
 * {@code pkg.Class*}, {@code pkg.Class} with its nested classes) and gives them any of:
 *
 * <ul>
 *   <li>{@code kernel} or {@code surrogate}: the {@link Kind}; a class no line gives one is {@link Kind#OUTSIDE};
 *   <li>{@code stand-in}: the run has the sandbox's class in its place, {@code determino.replace.} and the JDK's name
 *       unless {@code stand-in=}names another; {@code own}: a stand-in's helper, no JDK class of that name;
 *   <li>{@code as-program}: a copy or stand-in rewritten as the program's own code is;
 *   <li>{@code audited=}fields, then the reason to the end of the line: static fields of a STATELESS class (the host's,
 *       shared by every run) that may change after it is initialised ({@link MutableStatics}), reviewed as not
 *       changing in a way a run can see ({@link #audited});
 *   <li>{@code since=}N: names classes that only JDK N and later have; {@code before=}N: classes that JDK N and later
 *       don't have.
 * </ul>
 *
 * Where several lines name a class, the closest that gives a setting gives it ({@link Scope#compareTo}), setting by
 * setting.
 *
 * <p>These are facts of the release: what an edition's table can't change. How a call into a class synchronises, how a
 * copy steps and which classes are immutable are the edition's ({@code E2026_12}, read by {@code JdkTable}).
 */
public final class JdkClasses {
    private JdkClasses() {}

    /** What the run has of a JDK class. */
    public enum Kind {
        /** Shared with the host, because the JVM knows the class by identity or it is linkage machinery: audited. */
        KERNEL,
        /** The run has a surrogate: its own copy of the class, with its own statics, defined under another name and loaded in lieu of the real class. */
        SURROGATE,
        /** The run has the sandbox's own class in its place ({@link #standIn}). */
        STAND_IN,
        /** Shared with the host, and not audited yet: what every class no line names is, for now. */
        OUTSIDE
    }

    private static final String TABLE =
            """
            # Kernel. From the closure measurement's "cannot be a surrogate" candidates, by name only: a line doesn't
            # follow what its classes hold or implement (Thread.threadLocals is a ThreadLocal.ThreadLocalMap). To be
            # audited line by line.
            # Classes the JVM knows by identity.
            java.lang.Object                    kernel
            java.lang.String                    kernel
            java.lang.Class                     kernel
            java.lang.Thread                    kernel
            java.lang.ThreadGroup               kernel
            java.lang.VirtualThread             kernel
            java.lang.BaseVirtualThread         kernel
            java.lang.Throwable                 kernel
            java.lang.StackTraceElement         kernel
            java.lang.Record                    kernel
            java.lang.Enum                      kernel
            java.lang.ClassLoader               kernel
            java.lang.Module                    kernel
            java.lang.ModuleLayer               kernel
            java.lang.NamedPackage              kernel
            java.lang.Package                   kernel
            java.lang.System                    kernel
            java.lang.Shutdown                  kernel
            java.lang.StackWalker               kernel
            java.lang.StackStreamFactory        kernel
            java.lang.StackFrameInfo            kernel
            java.lang.LiveStackFrame            kernel
            java.lang.LiveStackFrameInfo        kernel
            java.lang.ClassValue                kernel
            java.lang.PublicMethods             kernel
            # The boxes and Void.
            java.lang.Boolean                   kernel
            java.lang.Byte                      kernel
            java.lang.Character                 kernel
            java.lang.Short                     kernel
            java.lang.Integer                   kernel
            java.lang.Long                      kernel
            java.lang.Float                     kernel
            java.lang.Double                    kernel
            java.lang.Void                      kernel
            # String's internals.
            java.lang.StringLatin1              kernel
            java.lang.StringUTF16               kernel
            java.lang.StringCoding              kernel
            java.lang.StringConcatHelper        kernel
            # Class loading and protection.
            java.security.SecureClassLoader     kernel
            java.security.ProtectionDomain      kernel
            java.security.CodeSource            kernel
            java.security.AccessController      kernel
            # Lambda and hidden-class linkage: dumps the classes it spins when jdk.invoke.MethodHandle.dumpClassFiles
            # (and the like) is set for the JVM.
            jdk.internal.util.ClassFileDumper   kernel
            # Linkage, reflection and the VM's own plumbing, with every package under them.
            java.lang.invoke.**                 kernel
            java.lang.reflect.**                kernel
            java.lang.ref.**                    kernel
            java.lang.runtime.**                kernel
            java.lang.module.**                 kernel
            java.lang.constant.**               kernel
            jdk.internal.misc.**                kernel
            jdk.internal.reflect.**             kernel
            jdk.internal.vm.**                  kernel
            jdk.internal.loader.**              kernel
            jdk.internal.module.**              kernel
            jdk.internal.access.**              kernel
            # The JDK's own copy of ASM: gone by JDK 25, which spins its classes with java.lang.classfile.
            jdk.internal.org.objectweb.asm.**   kernel before=25
            jdk.internal.invoke.**              kernel since=22
            jdk.internal.event.**               kernel
            sun.invoke.**                       kernel
            sun.reflect.**                      kernel
            # java.lang's exceptions and errors: the JVM throws them.
            java.lang.Exception                 kernel
            java.lang.RuntimeException          kernel
            java.lang.Error                     kernel
            java.lang.AbstractMethodError       kernel
            java.lang.ArithmeticException       kernel
            java.lang.ArrayIndexOutOfBoundsException kernel
            java.lang.ArrayStoreException       kernel
            java.lang.AssertionError            kernel
            java.lang.BootstrapMethodError      kernel
            java.lang.ClassCastException        kernel
            java.lang.ClassCircularityError     kernel
            java.lang.ClassFormatError          kernel
            java.lang.ClassNotFoundException    kernel
            java.lang.CloneNotSupportedException kernel
            java.lang.EnumConstantNotPresentException kernel
            java.lang.ExceptionInInitializerError kernel
            java.lang.IllegalAccessError        kernel
            java.lang.IllegalAccessException    kernel
            java.lang.IllegalArgumentException  kernel
            java.lang.IllegalCallerException    kernel
            java.lang.IllegalMonitorStateException kernel
            java.lang.IllegalStateException     kernel
            java.lang.IllegalThreadStateException kernel
            java.lang.IncompatibleClassChangeError kernel
            java.lang.IndexOutOfBoundsException kernel
            java.lang.InstantiationError        kernel
            java.lang.InstantiationException    kernel
            java.lang.InternalError             kernel
            java.lang.InterruptedException      kernel
            java.lang.LayerInstantiationException kernel
            java.lang.LinkageError              kernel
            java.lang.MatchException            kernel
            java.lang.NegativeArraySizeException kernel
            java.lang.NoClassDefFoundError      kernel
            java.lang.NoSuchFieldError          kernel
            java.lang.NoSuchFieldException      kernel
            java.lang.NoSuchMethodError         kernel
            java.lang.NoSuchMethodException     kernel
            java.lang.NullPointerException      kernel
            java.lang.NumberFormatException     kernel
            java.lang.OutOfMemoryError          kernel
            java.lang.ReflectiveOperationException kernel
            java.lang.SecurityException         kernel
            java.lang.StackOverflowError        kernel
            java.lang.StringIndexOutOfBoundsException kernel
            java.lang.TypeNotPresentException   kernel
            java.lang.UnknownError              kernel
            java.lang.UnsatisfiedLinkError      kernel
            java.lang.UnsupportedClassVersionError kernel
            java.lang.UnsupportedOperationException kernel
            java.lang.VerifyError               kernel
            java.lang.VirtualMachineError       kernel
            java.lang.WrongThreadException      kernel
            # Surrogates, whatever the scenario says.
            # The hash collections, loaded as surrogates but not stepped inside: so that their own calls to a key's hashCode reach the sandbox's (for a key
            # the JVM hashes by identity, a different order in every run otherwise).
            java.util.HashMap                   surrogate
            java.util.HashSet                   surrogate
            java.util.LinkedHashMap             surrogate
            java.util.LinkedHashSet             surrogate
            java.util.Hashtable                 surrogate
            java.util.IdentityHashMap           surrogate
            # Its keys are held by references, which must be the run's own: the host's are cleared when the host likes.
            java.util.WeakHashMap               surrogate
            # Left outside it would hash a key by the host's identity hash, and iterate in a different order every run.
            java.util.concurrent.ConcurrentHashMap surrogate
            # Its seeds and per-thread state are the host's otherwise.
            java.util.concurrent.ThreadLocalRandom surrogate
            # Its thread would run on the host's clock, unseen.
            java.util.Timer                     surrogate
            java.util.TimerThread               surrogate
            java.util.TaskQueue                 surrogate
            java.util.TimerTask                 surrogate
            # The two ends of a pipe wait for each other on its monitor.
            java.io.PipedInputStream            surrogate
            java.io.PipedOutputStream           surrogate
            java.io.PipedReader                 surrogate
            java.io.PipedWriter                 surrogate
            # Each run its own registry of JDBC drivers, which the guest's own driver classes register with.
            java.sql.DriverManager              surrogate
            java.sql.DriverInfo                 surrogate
            # Each process its own LogManager, root logger, levels, handlers and configuration (read from its own disk).
            java.util.logging.*                 surrogate
            # The JDK's HTTP client meets the world as the program does: its selector thread, sockets, timers and
            # executor are the run's. (It needs java.util.concurrent inside too: its futures and executor, left
            # outside, end the run by name.)
            java.net.http.**                    surrogate as-program
            jdk.internal.net.http.**            surrogate as-program
            # And its HTTP server.
            com.sun.net.httpserver.**           surrogate as-program
            sun.net.httpserver.**               surrogate as-program
            # And the client behind HttpURLConnection, which SocketsRt makes for an http: URL: its connections kept alive,
            # and the thread that closes them, are the run's. The JDK's java.net.HttpURLConnection is its superclass.
            sun.net.ApplicationProxy            surrogate as-program
            sun.net.NetworkClient               surrogate as-program
            sun.net.www.HeaderParser            surrogate
            sun.net.www.MessageHeader           surrogate
            sun.net.www.MeteredStream           surrogate as-program
            sun.net.www.URLConnection           surrogate as-program
            sun.net.www.http.**                 surrogate as-program
            sun.net.www.protocol.http.**        surrogate as-program
            # Stand-ins, where copying down to the natives would drag in a large subsystem for no benefit. Loaded
            # inside under the JDK class's surrogate name; the references and the asynchronous channels are written as a
            # program is (their monitors, waits and threads are the run's), the others call the machine directly.
            java.io.FileDescriptor              stand-in
            java.io.FileInputStream             stand-in
            java.io.FileOutputStream            stand-in
            java.io.FileReader                  stand-in
            java.io.FileWriter                  stand-in
            java.io.RandomAccessFile            stand-in
            java.lang.Thread$Builder            stand-in as-program
            java.lang.ref.Cleaner               stand-in as-program
            java.lang.ref.DeterminoGc           stand-in as-program own
            java.lang.ref.PhantomReference      stand-in as-program
            java.lang.ref.Reference             stand-in as-program
            java.lang.ref.ReferenceQueue        stand-in as-program
            java.lang.ref.SoftReference         stand-in as-program
            java.lang.ref.WeakReference         stand-in as-program
            java.net.DatagramSocket             stand-in
            java.net.InterfaceAddress           stand-in
            java.net.NetworkInterface           stand-in
            java.net.ServerSocket               stand-in
            java.net.Socket                     stand-in
            java.nio.channels.AsynchronousChannelGroup stand-in as-program
            java.nio.channels.AsynchronousFileChannel stand-in as-program
            java.nio.channels.AsynchronousOps   stand-in as-program own
            java.nio.channels.AsynchronousServerSocketChannel stand-in as-program
            java.nio.channels.AsynchronousSocketChannel stand-in as-program
            java.nio.channels.Buffers           stand-in own
            java.nio.channels.DatagramChannel   stand-in
            java.nio.channels.DeterminoSelector stand-in own
            java.nio.channels.FileChannel       stand-in
            java.nio.channels.FileLock          stand-in
            java.nio.channels.Pipe              stand-in
            java.nio.channels.SelectableChannel stand-in
            java.nio.channels.SelectionKey      stand-in
            java.nio.channels.Selector          stand-in
            java.nio.channels.ServerSocketChannel stand-in
            java.nio.channels.SocketChannel     stand-in
            java.nio.channels.spi.AbstractSelectableChannel stand-in
            java.nio.channels.spi.AbstractSelector stand-in
            java.nio.channels.spi.SelectorProvider stand-in
            java.util.logging.DeterminoLogging  stand-in own
            javax.net.ServerSocketFactory       stand-in
            javax.net.SocketFactory             stand-in
            javax.net.ssl.SSLServerSocket       stand-in
            javax.net.ssl.SSLServerSocketFactory stand-in
            javax.net.ssl.SSLSocket             stand-in
            javax.net.ssl.SSLSocketFactory      stand-in
            sun.util.logging.PlatformLogger     stand-in as-program
            # JDK internals a copy outside java.base can't name, which java.util.logging's copy holds and calls: the
            # sandbox's own of the same shape, shared by every run.
            jdk.internal.loader.ClassLoaderValue stand-in=nz.rd.determino.internal.jdk.ClassLoaderValue
            jdk.internal.access.JavaUtilResourceBundleAccess stand-in=nz.rd.determino.internal.jdk.ResourceBundleAccess
            # Audited: static fields of the host's classes every run shares (STATELESS) that may change once the class
            # is initialised (MutableStatics), each reviewed as changing in no way a run can see. Any other is refused.
            # A line names the fields of every supported JDK; a JDK whose class has no such field ignores the name.
            java.lang.Character$UnicodeBlock    audited=map filled by the constructor, which only the initialiser calls
            java.lang.CharacterDataLatin1       audited=sharpsMap returned only to String's toUpperCase, which copies it
            java.lang.Class                     audited=reflectionFactory set on first use to the one ReflectionFactory
            java.lang.ThreadLocal               audited=nextHashCode,DUMPING_STACK nextHashCode places each ThreadLocal in a thread's map; no answer depends on where. DUMPING_STACK (JDK 25) is a key printStackTrace sets in the current thread's map and removes, only under -Djdk.traceVirtualThreadLocals
            java.lang.Throwable$SentinelHolder  audited=STACK_TRACE_SENTINEL a marker compared by identity, never written
            java.math.BigDecimal                audited=BIG_TEN_POWERS_TABLE a cache of powers of ten: the same values whichever run computes them
            java.math.BigInteger                audited=powerCache a cache of powers for radix conversion: the same values whichever run computes them
            java.time.Clock                     audited=offset the host's own clock's, which no run reads: a run's clocks are its own (HostCalls.timeCall)
            # Caches of immutable values computed from the JDK's own locale and zone data: the same answers in every run,
            # and within a run one object for one key, cached or not.
            java.time.ZoneOffset                audited=SECONDS_CACHE,QUARTER_CACHE,ID_CACHE offsets by seconds (JDK 21; by quarter-hour in JDK 25) and by id
            java.time.format.DecimalStyle       audited=CACHE styles by locale
            java.time.format.DateTimeTextProvider audited=CACHE field texts by locale
            java.time.format.DateTimeFormatterBuilder$DayPeriod audited=DAYPERIOD_CACHE day periods by locale
            java.time.format.DateTimeFormatterBuilder$DayPeriodPrinterParser audited=DAYPERIOD_LOCALESTORE day-period texts by locale
            java.time.format.DateTimeFormatterBuilder$LocalizedPrinterParser audited=FORMATTER_CACHE localized formatters by locale and style
            java.time.format.DateTimeFormatterBuilder$ZoneIdPrinterParser audited=cachedPrefixTree,cachedPrefixTreeCI the zone ids' parse trees, rebuilt when the ids change
            java.time.format.DateTimeFormatterBuilder$ZoneTextPrinterParser audited=cache zone names by zone and locale
            java.time.temporal.WeekFields       audited=CACHE week definitions by locale
            java.util.regex.PrintPattern        audited=ids numbers nodes for Pattern's debugging print only, which nothing calls
            """;

    /** Where the sandbox's stand-ins are, under the JDK class's name. */
    public static final String REPLACEMENT = "determino.replace.";

    private static final ScopeKey<Kind> KIND = ScopeKey.of("kind");
    private static final ScopeKey<String> STAND_IN = ScopeKey.of("standIn");
    private static final ScopeKey<Boolean> AS_PROGRAM = ScopeKey.of("asProgram");
    private static final ScopeKey<Audit> AUDITED = ScopeKey.of("audited");

    /** Static fields of a STATELESS class (binary name) reviewed as changing in no way a run can see, and why. */
    public record Audit(String className, Set<String> fields, String reason) {}

    /** One line of the table. Settings it doesn't give are null (or false). */
    record Entry(
            Scope scope,
            Kind kind,
            String standIn,
            boolean asProgram,
            boolean own,
            int since,
            int before,
            Audit audited) {}

    static final List<Entry> ENTRIES = parse(TABLE);

    /**
     * The table as scoped settings: the kind, the stand-in, whether a class is rewritten as the program, and the
     * audits.
     */
    private static final ScopeTable SCOPES = scopes(ENTRIES);

    /** The binary names of the sandbox's stand-ins that every run shares: not loaded under a surrogate name. */
    private static final Set<String> SHARED_STAND_INS = ENTRIES.stream()
            .map(Entry::standIn)
            .filter(s -> s != null && !s.startsWith(REPLACEMENT))
            .collect(Collectors.toUnmodifiableSet());

    /** The kind of a JDK class (binary or internal name, nested classes with their outer class's). */
    public static Kind kind(String className) {
        if (SCOPES.get(STAND_IN, className) != null) {
            return Kind.STAND_IN;
        }
        Kind k = SCOPES.get(KIND, className);
        return k == null ? Kind.OUTSIDE : k;
    }

    /**
     * Whether the host's own class is in the kernel. The run may still have a stand-in in its place: the JVM's
     * collector knows {@code java.lang.ref.Reference}, and the JDK's code outside uses it, while the run has its own.
     */
    public static boolean inKernel(String className) {
        return SCOPES.get(KIND, className) == Kind.KERNEL;
    }

    /** The binary name of the sandbox's class that takes a JDK class's place in the run, or null if none does. */
    public static String standIn(String className) {
        return SCOPES.get(STAND_IN, className);
    }

    /** Whether a class (binary or internal name) is one of the sandbox's stand-ins that every run shares. */
    public static boolean isSharedStandIn(String className) {
        return SHARED_STAND_INS.contains(className.replace('/', '.'));
    }

    /**
     * Whether a class is the JDK's own: defined by the boot or the platform loader, or of a module of the JDK's that the
     * application's loader defines, as it does the class path (javac, jar, the attach API).
     */
    public static boolean isJdk(Class<?> c) {
        ClassLoader l = c.getClassLoader();
        return l == null
                || l == ClassLoader.getPlatformClassLoader()
                || c.getModule().isNamed() && Tools.MODULES.contains(c.getModule());
    }

    /** The JDK's modules that the application's loader defines. */
    private static final class Tools {
        static final Set<Module> MODULES = ModuleLayer.boot().configuration().modules().stream()
                .filter(m -> m.reference()
                        .location()
                        .filter(at -> "jrt".equals(at.getScheme()))
                        .isPresent())
                .map(m -> ModuleLayer.boot().findModule(m.name()).orElseThrow())
                .filter(m -> m.getClassLoader() == ClassLoader.getSystemClassLoader())
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The static fields of a class (binary or internal name) reviewed as changing in no way a run can see, though
     * {@link MutableStatics} finds they may, with why; null if none are. A line names the class itself, not its nested
     * classes.
     */
    public static Audit audited(String className) {
        Audit a = SCOPES.get(AUDITED, className);
        return a != null && a.className().equals(className.replace('/', '.')) ? a : null;
    }

    /** Whether a copy or stand-in of the class is rewritten as the program's own code is. */
    public static boolean asProgram(String className) {
        return SCOPES.is(AS_PROGRAM, className);
    }

    private static List<Entry> parse(String table) {
        List<Entry> out = new ArrayList<>();
        for (String line : table.split("\n")) {
            String[] words = line.strip().split("\\s+");
            if (words[0].isEmpty() || words[0].startsWith("#")) {
                continue;
            }
            Kind kind = null;
            String standIn = null;
            boolean asProgram = false, own = false;
            int since = 0;
            int before = Integer.MAX_VALUE;
            Audit audited = null;
            for (int i = 1; i < words.length && audited == null; i++) {
                String w = words[i];
                switch (w) {
                    case "kernel" -> kind = Kind.KERNEL;
                    case "surrogate" -> kind = Kind.SURROGATE;
                    case "stand-in" -> standIn = REPLACEMENT + words[0];
                    case "as-program" -> asProgram = true;
                    case "own" -> own = true;
                    default -> {
                        if (w.startsWith("stand-in=")) {
                            standIn = w.substring("stand-in=".length());
                        } else if (w.startsWith("since=")) {
                            since = Integer.parseInt(w.substring("since=".length()));
                        } else if (w.startsWith("before=")) {
                            before = Integer.parseInt(w.substring("before=".length()));
                        } else if (w.startsWith("audited=") && i + 1 < words.length) {
                            audited = new Audit(
                                    words[0],
                                    Set.of(w.substring("audited=".length()).split(",")),
                                    String.join(" ", Arrays.copyOfRange(words, i + 1, words.length)));
                        } else {
                            throw new IllegalStateException("JdkClasses: " + w + " in: " + line);
                        }
                    }
                }
            }
            out.add(new Entry(Scope.parse(words[0]), kind, standIn, asProgram, own, since, before, audited));
        }
        return List.copyOf(out);
    }

    private static ScopeTable scopes(List<Entry> entries) {
        ScopeTable.Builder b = ScopeTable.builder();
        for (Entry e : entries) {
            if (e.kind() != null) {
                b.put(e.scope(), KIND, e.kind());
            }
            if (e.standIn() != null) {
                b.put(e.scope(), STAND_IN, e.standIn());
            }
            if (e.asProgram()) {
                b.put(e.scope(), AS_PROGRAM, true);
            }
            if (e.audited() != null) {
                b.put(e.scope(), AUDITED, e.audited());
            }
        }
        return b.build();
    }
}
