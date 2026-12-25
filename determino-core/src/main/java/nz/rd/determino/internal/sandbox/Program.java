package nz.rd.determino.internal.sandbox;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.internal.jdk.JdkClasses;
import nz.rd.determino.internal.jdk.MutableStatics;
import nz.rd.determino.internal.scope.JdkScopes;
import nz.rd.determino.internal.scope.Scope;
import nz.rd.determino.internal.scope.ScopeTable;
import org.objectweb.asm.ClassReader;

/**
 * A program's classes, rewritten once however many runs and nodes use them: every run, and every node of a run,
 * defines its own classes from the same bytes (so has its own statics), and they all share one site table. How they
 * are rewritten is its {@link Rewriting}.
 */
public final class Program {
    static {
        Threads.init(); // A program is made before any run of it: carriers are made fresh from the first run on.
    }

    /**
     * Where surrogates are named: the JDK's own classes, rewritten and loaded in lieu of the real class, by their own
     * internal names under this prefix. (A stand-in under {@link #REPLACEMENT} is determino's own hand-written code
     * instead, loaded under the same prefix.)
     */
    public static final String SURROGATE = "determino/surrogate/";

    /** {@code java.util.logging}'s package, as internal names start. */
    static final String LOGGING = "java/util/logging/";

    /** Where the sandbox's own stand-ins for JDK classes are, under the JDK class's name (sockets). */
    static final String REPLACEMENT = JdkClasses.REPLACEMENT.replace('.', '/');

    public final ClassLoader source;
    /** How the classes are rewritten. */
    public final Rewriting rewriting;
    /** What runs it ({@link #shared}): programs are shared only between scenarios with the same. */
    private final Object entry;

    public final Sites sites;
    /** What the JVM's exceptions for a null say, by where and what they said of the rewritten code: {@link NullText}. */
    final Map<String, String> nullTexts = new ConcurrentHashMap<>();

    private final SiteRewriter rewriter;
    private final Map<String, byte[]> rewritten;
    /** The classes (binary names) whose static initialiser the run calls, as {@link SiteRewriter#INIT_BODY}. */
    final Set<String> initialisers;
    /**
     * The classes (binary names) among {@link #initialisers} that are the JDK's copies: the run calls their
     * initialisers as the JVM would have ({@link ClassInit}), with no step of their own, even where the copy's code is
     * stepped inside.
     */
    final Set<String> unsteppedInitialisers;
    /** The program's interfaces (binary names) with a static initialiser. */
    final Set<String> interfaceInitialisers;

    /** Those of {@link #interfaceInitialisers} with a default method: a class's initialisation is theirs too (JLS 12.4.1). */
    final Set<String> initialisedWithClasses;
    /**
     * The static finals the rewriter made writable for {@link #initialisers}, by class (binary name) and field, as
     * {@code Class.field}: reflection shows them final still ({@link ClassesRt#fieldModifiers}).
     */
    final Set<String> unfinalled;
    /** Whether a run's loader may be given to another run ({@link #giveBack}). */
    final ClassReuse classReuse;
    /** The arrays {@link #defined} made: handed to defineClass again (a loader's override passing them on), as they are. */
    private final WeakIdentityMap<Boolean> definedBytes;

    /** The JDK classes the scenario lists to bring inside ({@link Rewriting#surrogates}), by name or by package. */
    private final ScopeTable listed;

    /**
     * Whether the run has its own ForkJoinPool (java.util.concurrent is inside): then what the JDK runs on the common
     * pool is copied too, not stepped inside ({@link #parallelHelper}), so that its tasks run on the run's common pool,
     * and a stream the JDK's code makes is the run's copy ({@code CommonPoolRt.adoptStream}).
     */
    final boolean commonPoolInside;

    /**
     * Where each JDK class runs and how: the scenario's {@link #listed} classes over the JDK's defaults
     * ({@link JdkScopes}), with the common pool's helpers where the pool is inside.
     */
    final ScopeTable scopes;

    /** Each class's {@link ClassView}, resolved once: {@link #view}. */
    private final ClassView.Views views;

    /** Whether {@link #shared} shares programs ({@code -Ddetermino.internal.sharePrograms=false}: never). */
    static volatile boolean share = SystemProperties.flag(SystemProperties.INTERNAL_SHARE_PROGRAMS, true);

    /**
     * At most this many programs that have rewritten a class are kept for {@link #shared}, and as many that haven't, the
     * least recently asked for going first. Kept apart because each step of a scenario's builder makes a program
     * (treat, memoryModel, ...: a score for one of ConcurrencyBugsTest's) and only the last is run: in one list,
     * building a scenario pushed out the program the last one ran.
     */
    static final int MAX_SHARED = 16;

    private record SharedKey(ClassLoader source, Rewriting rewriting, boolean reuse, Object entry) {}

    /** By when last asked for ({@link #shared}), oldest first. */
    private static final Map<SharedKey, Program> SHARED = new java.util.LinkedHashMap<>(16, 0.75f, true);

    /**
     * {@code source}'s classes rewritten as {@code rewriting} says: the program an earlier scenario made for the same,
     * if there is one, so that the classes are rewritten once rather than once a scenario. A program's runs don't depend
     * on which runs it has had before: its classes are the same bytes and sites whichever rewrote them first
     * (RewrittenBytesTest), and a reused loader gives the run a new one would ({@link #verifyReuse}).
     *
     * <p>Only for the same {@code entry} (a scenario's class and method; for a cluster, the cluster): a program's
     * loaders go from run to run, and a loader that ran another entry point has defined its classes (a different
     * {@code getDefinedPackages()}, for one), which only a check could catch; and its checks sample runs once a
     * program has seen {@link #LABELS_CHECKED} labels, which scenarios sharing it would reach together.
     */
    public static Program shared(ClassLoader source, Rewriting rewriting, Object entry) {
        java.util.Objects.requireNonNull(entry, "entry");
        if (!share) {
            return new Program(source, rewriting, entry);
        }
        SharedKey key = new SharedKey(source, rewriting, reuse, entry);
        synchronized (SHARED) {
            Program p = SHARED.get(key);
            if (p == null) {
                // Another entry point's program with the same classes: its rewriting (bytes, sites, views) is shared,
                // as rewriting them again would give the same; its loaders and reuse checks are its own.
                Program core = null;
                for (var e : SHARED.entrySet()) {
                    SharedKey k = e.getKey();
                    if (k.source() == source
                            && k.reuse() == reuse
                            && k.rewriting().equals(rewriting)) {
                        core = e.getValue();
                        break;
                    }
                }
                p = core == null ? new Program(source, rewriting, entry) : new Program(core, entry);
                SHARED.put(key, p);
                trimShared(p);
            }
            return p;
        }
    }

    /** Drops the oldest programs of {@link #SHARED} past {@link #MAX_SHARED} of each kind, used or not; never {@code kept}. */
    private static void trimShared(Program kept) {
        int used = 0;
        int unused = 0;
        for (Program p : SHARED.values()) {
            if (p.rewroteAny()) {
                used++;
            } else {
                unused++;
            }
        }
        for (var i = SHARED.values().iterator(); i.hasNext() && (used > MAX_SHARED || unused > MAX_SHARED); ) {
            Program p = i.next();
            boolean u = p.rewroteAny();
            if (p != kept && (u ? used > MAX_SHARED : unused > MAX_SHARED)) {
                i.remove();
                if (u) {
                    used--;
                } else {
                    unused--;
                }
            }
        }
    }

    /** Whether this program has rewritten a class: whether a run has used it. */
    boolean rewroteAny() {
        return !rewritten.isEmpty();
    }

    /** Whether {@link #shared} still has this program, to give to the next scenario that asks for it: for tests. */
    public boolean isShared() {
        synchronized (SHARED) {
            return SHARED.containsValue(this);
        }
    }

    /** Turns {@link #shared} on or off, whatever the property says: for tests that count a program's own loaders. */
    public static void sharePrograms(boolean on) {
        share = on;
    }

    /** Whether {@link #shared} shares programs ({@link #sharePrograms(boolean)}): for tests, to put it back. */
    public static boolean sharesPrograms() {
        return share;
    }

    /** {@code source}'s classes, rewritten with nothing extra ({@link Rewriting#NONE}). */
    public Program(ClassLoader source) {
        this(source, Rewriting.NONE);
    }

    public Program(ClassLoader source, Rewriting rewriting) {
        this(source, rewriting, new Object());
    }

    /** As {@link #Program(ClassLoader, Rewriting)}, for {@code entry} ({@link #shared}). */
    private Program(ClassLoader source, Rewriting rewriting, Object entry) {
        this.entry = entry;
        this.sites = new Sites();
        this.rewritten = new ConcurrentHashMap<>();
        this.initialisers = ConcurrentHashMap.newKeySet();
        this.unsteppedInitialisers = ConcurrentHashMap.newKeySet();
        this.interfaceInitialisers = ConcurrentHashMap.newKeySet();
        this.initialisedWithClasses = ConcurrentHashMap.newKeySet();
        this.unfinalled = ConcurrentHashMap.newKeySet();
        this.classReuse = new ClassReuse();
        this.definedBytes = new WeakIdentityMap<>();
        this.classFilesRead = new ConcurrentHashMap<>();
        this.reuseClasses = reuse;
        this.usesChecked = usesChecked(rewriting);
        this.sharesUnseen = sharesUnseen(rewriting);
        this.source = source;
        this.rewriting = rewriting;
        this.listed = JdkScopes.underTest(rewriting.surrogates());
        this.commonPoolInside = listed.is(JdkScopes.OWN_COPY, "java.util.concurrent.ForkJoinPool");
        ScopeTable builtIn = rewriting.jdk().builtIn(commonPoolInside);
        this.scopes = listed.over(builtIn);
        this.views = new ClassView.Views(rewriting.jdk(), rewriting.treatments(), listed, builtIn, rewriting);
        this.rewriter = new SiteRewriter(this, sites);
    }

    /**
     * A program for {@code entry} over {@code core}'s classes ({@link #shared}): the same rewriting, shared (bytes,
     * sites, what the rewriter found, views); loaders, their reuse and its checks of its own.
     */
    private Program(Program core, Object entry) {
        this.entry = entry;
        this.reuseClasses = reuse;
        this.usesChecked = core.usesChecked;
        this.sharesUnseen = core.sharesUnseen;
        this.source = core.source;
        this.rewriting = core.rewriting;
        this.sites = core.sites;
        this.rewriter = core.rewriter;
        this.rewritten = core.rewritten;
        this.initialisers = core.initialisers;
        this.unsteppedInitialisers = core.unsteppedInitialisers;
        this.interfaceInitialisers = core.interfaceInitialisers;
        this.initialisedWithClasses = core.initialisedWithClasses;
        this.unfinalled = core.unfinalled;
        this.classReuse = core.classReuse;
        this.definedBytes = core.definedBytes;
        this.classFilesRead = core.classFilesRead;
        this.listed = core.listed;
        this.commonPoolInside = core.commonPoolInside;
        this.scopes = core.scopes;
        this.views = core.views;
    }

    /** The edition's JDK table this program is rewritten under. */
    JdkTable jdk() {
        return rewriting.jdk();
    }

    /** The same source rewritten another way: another program ({@link #shared}). */
    public Program with(Rewriting rewriting) {
        return shared(source, rewriting, entry);
    }

    /** A class by binary or internal name, a JDK copy by the JDK class's own name: as a scope names it. */
    static String scoped(String className) {
        String n = className.replace('/', '.');
        return n.startsWith(Scope.SURROGATE) ? n.substring(Scope.SURROGATE.length()) : n;
    }

    // Where the JDK's classes run.

    /**
     * Whether a JDK class (by its internal name, outer class) is one that, with the common pool inside, is copied, not
     * stepped inside: java.util.stream's implementation (every class but its public interfaces) and the helpers of
     * Arrays' parallel methods ({@link JdkScopes#WITH_COMMON_POOL}). As the hash collections: their own fields aren't
     * locations and their own code takes no steps; the fork-join tasks they run are the run's, and so are the
     * program's lambdas they call.
     */
    boolean parallelHelper(String outer) {
        return scopes.is(JdkScopes.POOL_HELPER, outer);
    }

    /**
     * How a class (internal name; a copy by its surrogate name) is treated: the four treatment options as the rules
     * resolve at it ({@link ClassView.Views}), once per class. Every decision the rewriter and the runtime make about a
     * class reads its view.
     *
     * <ul>
     *   <li>The program's own classes are UNDER_TEST: the BUILT_IN run value.
     *   <li>A copy is stepped inside unless a scope says not ({@link JdkScopes#STEPPED_INSIDE}, by its outer class): then
     *       it is UNDER_TEST too. Not stepped inside (the hash collections, java.util, the common pool's helpers), it
     *       is THREAD_SAFE or NOT_THREAD_SAFE, as the JDK table says a call into the JDK's class synchronises or not; NOT_THREAD_SAFE
     *       without its check unless {@code usesChecked}, or if the class is immutable ({@code JdkClasses.immutable}:
     *       {@code List.of}'s, the empty and singleton collections).
     *   <li>A stand-in is the sandbox's own code, which takes its steps through the machine: stepped inside. (Its
     *       reads of the program's arrays are the JDK's kind, from memory: {@code SiteRewriter} lets the thread's
     *       buffered stores through before a call into one.)
     *   <li>Any other class is the host's (the JDK's, the sandbox's own, an array): STATELESS, or the internal
     *       HOST_THREAD_SAFE, as a call into it synchronises or not.
     * </ul>
     */
    public ClassView view(String internalName) {
        return views.of(internalName);
    }

    /**
     * Why a USER treatment rule that names one class exactly ({@code treat(Treatment.THREAD_SAFE, "com.acme.Cache")})
     * can't be what that class takes, or null: the user named it, so a silent no-op would surprise. A pattern applies
     * where it can and is refused for no class.
     */
    public String refusedTreatment() {
        for (Rewriting.TreatmentRule r : rewriting.treatments()) {
            if (r.scope() == null) { // A run value: refused if a program class no pattern names can't take it.
                String why = view(ANY_PROGRAM_CLASS).refuses(r.option(), r.value(), true);
                if (why != null) {
                    return r.option().text() + "=" + r.value() + " for the run is refused: a program class " + why;
                }
                continue;
            }
            String exact = r.scope().exactClass();
            if (exact == null) {
                continue;
            }
            String internal = exact.replace('.', '/');
            String name = !ClassFacts.isGuest(internal) && hasSurrogate(internal) ? SURROGATE + internal : internal;
            String why = view(name).refuses(r.option(), r.value(), ClassFacts.isGuest(name));
            if (why != null) {
                return r.option().text() + "(" + exact + ")=" + r.value() + " is refused: " + exact + " " + why;
            }
        }
        return null;
    }

    /**
     * Why a USER rule of an access-level option ({@code hoistedReads}, {@code memoryModel}, {@code unsteppedArrays} and
     * the others matched against code, a field's class or an object's class) that names {@code exact} exactly can't
     * apply there, or null: it needs {@code steps=INSIDE}, as only code stepped inside has accesses the machine sees. A
     * silent no-op would surprise. A pattern applies to the classes it names that are inside.
     */
    public String refusedAccessRule(String rule, String exact) {
        String internal = exact.replace('.', '/');
        String name = !ClassFacts.isGuest(internal) && hasSurrogate(internal) ? SURROGATE + internal : internal;
        ClassView v = view(name);
        return v.steppedInside()
                ? null
                : rule + " is refused: " + exact + " is " + v + " (steps=" + v.steps() + "), so the machine sees no"
                        + " access in it for the rule to change: it needs steps=INSIDE. Treat it "
                        + nz.rd.determino.Treatment.UNDER_TEST.name() + ", or leave the rule out";
    }

    /** What the name of a class is to this program: the class, a package that a scope has taken for one, or nothing. */
    public enum Named {
        CLASS,
        PACKAGE,
        NOTHING
    }

    private final ConcurrentHashMap<String, Named> named = new ConcurrentHashMap<>();

    /** What {@code exact} (binary) names, on the program's class path or in the JDK. */
    public Named named(String exact) {
        return named.computeIfAbsent(exact, name -> {
            String internal = name.replace('.', '/');
            if (source.getResource(internal + ".class") != null
                    || ClassLoader.getPlatformClassLoader().getResource(internal + ".class") != null) {
                return Named.CLASS;
            }
            return Scope.isJdkPackage(name) || source.getResource(internal + "/") != null
                    ? Named.PACKAGE
                    : Named.NOTHING;
        });
    }

    /**
     * Why the run can't have a {@code ForkJoinPool} inside, or null: its workers and its tasks use one another's fields, so
     * they come inside together; from JDK 25 its scheduler too, whose tasks are ForkJoinTasks.
     */
    public String refusedPool() {
        if (!commonPoolInside) {
            return null;
        }
        List<String> together = java.util.stream.Stream.of(
                        "ForkJoinPool", "ForkJoinTask", "ForkJoinWorkerThread", "DelayScheduler")
                .filter(c -> named("java.util.concurrent." + c) == Named.CLASS)
                .toList();
        for (String name : together.subList(1, together.size())) {
            String with = "java.util.concurrent." + name;
            if (!listed.is(JdkScopes.OWN_COPY, with)) {
                return "java.util.concurrent.ForkJoinPool is inside and " + with
                        + " is not, and neither runs without the"
                        + " other. Bring in all that they use with treat(Treatment."
                        + nz.rd.determino.Treatment.UNDER_TEST.name() + ", \"java.util.concurrent.**\"), or name "
                        + String.join(", ", together);
            }
        }
        return null;
    }

    /** Whether {@code scope} names JDK classes (not {@code **}): {@code treat(UNDER_TEST, scope)} brings them inside. */
    public static boolean namesJdkClasses(nz.rd.determino.internal.scope.Scope scope) {
        return !scope.everything() && !ClassFacts.isGuest(scope.named().replace('.', '/'));
    }

    /** A program class's name that no scope a scenario can write names but {@code **}: what the run values give. */
    private static final String ANY_PROGRAM_CLASS = "$determino$/AnyProgramClass";

    /** Why {@code className} (binary) can't be the run's entry class, or null: the run's first thread must take steps. */
    public String refusedEntry(String className) {
        ClassView v = view(className.replace('.', '/'));
        return v.steppedInside()
                ? null
                : className + " is the run's entry class, and is " + v + " (steps=" + v.steps() + "): the run's first"
                        + " thread must take steps. Treat it " + nz.rd.determino.Treatment.UNDER_TEST.name();
    }

    /**
     * Of a thread found running while the run takes no step (stack top first): the program's code it is in, if that
     * class isn't stepped inside, where a loop waiting for another thread spins unseen. Null otherwise.
     */
    String runningUnstepped(StackTraceElement[] stack) {
        for (StackTraceElement f : stack) {
            String c = f.getClassName();
            if (c.startsWith("nz.rd.determino.")
                    || c.startsWith(SURROGATE_BINARY)
                    || !ClassFacts.isGuest(c.replace('.', '/'))) {
                continue;
            }
            ClassView v = view(c.replace('.', '/'));
            if (v.steppedInside()) {
                return null;
            }
            return "it runs " + c + "." + f.getMethodName() + ", which is " + v + " (steps=" + v.steps() + "): no step"
                    + " is taken inside it, so a loop there that waits for another thread spins unseen. Treat it "
                    + nz.rd.determino.Treatment.UNDER_TEST.name();
        }
        return null;
    }

    /**
     * The view of a class of the host's (binary or internal name), which no run has a copy of: the BUILT_IN rules'
     * alone, the same for every program under this one's JDK table ({@link JdkTable#hostView}).
     */
    ClassView hostView(String className) {
        return rewriting.jdk().hostView(className);
    }

    /** {@link #refusedStateless}'s answers by class (internal name), "" for none: the same for every program. */
    private static final Map<String, String> STATELESS_REFUSALS = new ConcurrentHashMap<>();

    /**
     * Why the run may not use a class (internal name) it treats as {@link nz.rd.determino.Treatment#STATELESS}, the host's own, shared
     * by every run: it has static state that may change once it is initialised
     * ({@link MutableStatics}), which the JDK table hasn't reviewed as changing in no way a run can see
     * ({@link JdkClasses#audited}); one run could see what another left there. Null if it may, or if the class isn't
     * STATELESS. Decided once per class in the JVM.
     */
    String refusedStateless(String internalName) {
        if (internalName.startsWith("[") || !view(internalName).is(nz.rd.determino.Treatment.STATELESS)) {
            return null;
        }
        String why = STATELESS_REFUSALS.computeIfAbsent(internalName, Program::statelessRefusal);
        return why.isEmpty() ? null : why;
    }

    static String statelessRefusal(String internalName) {
        String name = internalName.replace('/', '.');
        try {
            Class.forName(name, false, ClassLoader.getPlatformClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            // Only the JDK table makes a class STATELESS, and it names only the JDK's: never the sandbox's own.
            if (internalName.startsWith("nz/rd/determino/") || internalName.startsWith("org/objectweb/asm/")) {
                throw new IllegalStateException(
                        name + " is not the JDK's, yet treated as " + nz.rd.determino.Treatment.STATELESS, e);
            }
            return ""; // Not in this JDK: linking the program's use of it fails as it would anywhere.
        }
        JdkClasses.Audit audit = JdkClasses.audited(name);
        for (Map.Entry<String, String> f : MutableStatics.of(name).entrySet()) {
            if (audit == null || !audit.fields().contains(f.getKey())) {
                return name + " is the host's class, which every run shares (" + nz.rd.determino.Treatment.STATELESS
                        + "), and its static "
                        + f.getKey()
                        + " may change (" + f.getValue() + "): one run could see what another left there";
            }
        }
        return "";
    }

    /**
     * Whether a JDK class (by internal name) is one of {@code java.util.logging}'s, always copied ({@link JdkClasses}):
     * each process its own {@code LogManager}, root logger, levels, handlers and configuration (read from its own
     * disk), never the host JVM's. The JDK's own code outside (its {@code PlatformLogger}s) keeps logging to the
     * host's.
     */
    static boolean isLogging(String internalName) {
        return internalName.startsWith(LOGGING) && internalName.indexOf('/', LOGGING.length()) < 0;
    }

    /**
     * The name to load for a class named by a string, where no run's program is at hand (a logging configuration's
     * handler classes): {@code java.util.logging}'s are the run's own, under their surrogate names; any other name as it
     * is. With a program, {@link #loadNameIn}.
     */
    static String loadName(String name) {
        return name != null && isLogging(name.replace('.', '/')) ? SURROGATE_BINARY + name : name;
    }

    /**
     * The name to load for a class the program names by a string ({@code Class.forName}, {@code loadClass}): a JDK
     * class the run copies is the run's copy, under its surrogate name (an array of one, an array of the copy); any other
     * name as it is.
     */
    String loadNameIn(String name) {
        if (name == null || name.startsWith(SURROGATE_BINARY)) {
            return name;
        }
        int dims = 0;
        while (dims < name.length() && name.charAt(dims) == '[') {
            dims++;
        }
        if (dims > 0) {
            if (name.length() < dims + 3 || name.charAt(dims) != 'L' || !name.endsWith(";")) {
                return name;
            }
            String element = name.substring(dims + 1, name.length() - 1);
            String loaded = loadNameIn(element);
            return loaded.equals(element) ? name : name.substring(0, dims + 1) + loaded + ";";
        }
        String internal = name.replace('.', '/');
        return isLogging(internal) || hasSurrogate(internal) ? SURROGATE_BINARY + name : name;
    }

    // What a copy is called.

    /** {@link #SURROGATE} as binary names start. */
    static final String SURROGATE_BINARY = SURROGATE.replace('/', '.');

    /**
     * Whether a class is one of a run's copies of a JDK class (a surrogate, or a stand-in for one): defined under its
     * surrogate name, and going by the JDK class's own ({@link Loader#loadClass}). Asks the run's loader, not the name.
     */
    public static boolean isCopy(Class<?> c) {
        return c.getClassLoader() instanceof Loader l && l.surrogateNames.containsKey(c);
    }

    /**
     * Whether {@code type} is a copy (or an array of one) that the classes of {@code from} see: those of the copy's own run.
     * They do as a JVM's classes see the JDK's, whichever loader defines them ({@link
     * nz.rd.determino.internal.host.HostAgent} has the JDK ask).
     */
    public static boolean copyVisible(Class<?> type, ClassLoader from) {
        Class<?> c = type;
        while (c.isArray()) {
            c = c.getComponentType();
        }
        return from != null && isCopy(c) && runsLoader(from) == c.getClassLoader();
    }

    /**
     * How a class a run's loader defined is treated ({@code treatment(String)}): the program's, or a copy, by the name
     * it was defined under. Null for any other class.
     */
    public static ClassView view(Class<?> c) {
        return loaderOf(c) instanceof Loader l ? l.program().view(definedName(c).replace('.', '/')) : null;
    }

    /**
     * The binary name a class is defined under, which the JVM links it by and the rewriter's sites and scopes name it
     * by: a copy's surrogate name ({@code determino.surrogate.java.util.concurrent.ConcurrentHashMap}), though it shows the
     * JDK's; any other class's (an array's included) {@link Class#getName}.
     */
    public static String definedName(Class<?> c) {
        if (c.getClassLoader() instanceof Loader l) {
            String n = l.surrogateNames.get(c);
            if (n != null) {
                return n;
            }
        }
        return c.getName();
    }

    /**
     * Whether a stack frame named for a JDK class is a copy the run's loader defined ({@link #hasSurrogate}), rather
     * than the JDK's own code left outside. The run's loader is unnamed, as the java launcher's is before JDK 21 and as
     * any application class's loader is to a stack trace: a named loader's frames print with its name in front
     * ({@code my-loader//com.example.Foo.main}), which no program's do on a JVM. So a frame doesn't say which it is:
     * code of the run can call no {@code java.util.HashMap} but the copy's, and that is what a frame so named on a
     * run's thread is taken for.
     */
    boolean frameIsCopy(String internalName) {
        return hasSurrogate(internalName) && view(SURROGATE + internalName).ownCopy();
    }

    /** {@code Class.name} and {@code Class.packageName}, which every name a class shows is made from. */
    private static final VarHandle CLASS_NAME, CLASS_PACKAGE;

    static {
        MethodHandles.Lookup trusted = Rt.trustedLookup();
        try {
            CLASS_NAME = trusted.findVarHandle(Class.class, "name", String.class);
            CLASS_PACKAGE = trusted.findVarHandle(Class.class, "packageName", String.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * A copy shows {@code name} (binary) as its own: its {@code getName}, {@code toString}, {@code getTypeName},
     * {@code getPackageName}, {@code getPackage}, and the names of its frames in stack traces, to every caller. The
     * JVM links it by the name it was defined under all the same.
     */
    static void show(Class<?> c, String name) {
        CLASS_NAME.setVolatile(c, name);
        int dot = name.lastIndexOf('.');
        // Interned, as the JDK's own: access checks compare packages by identity (VerifyAccess.isSamePackage).
        CLASS_PACKAGE.setVolatile(c, dot < 0 ? "" : name.substring(0, dot).intern());
    }

    /**
     * Runs {@code action} with the copies among {@code classes} (and the element classes of arrays among them) showing
     * the names they were defined under, then the JDK's again: for the JDK's own code that writes a class's name into
     * bytecode the JVM is to link ({@code LambdaMetafactory}). The run's other threads may see a surrogate name meanwhile.
     */
    static <T, E extends Throwable> T asDefined(Iterable<Class<?>> classes, Action<T, E> action) throws E {
        java.util.List<Class<?>> copies = new java.util.ArrayList<>();
        for (Class<?> c : classes) {
            while (c != null && c.isArray()) {
                c = c.getComponentType();
            }
            if (c != null && isCopy(c) && !copies.contains(c)) {
                copies.add(c);
            }
        }
        if (copies.isEmpty()) {
            return action.run();
        }
        synchronized (Loader.RENAMING) {
            for (Class<?> c : copies) {
                show(c, definedName(c));
            }
            try {
                return action.run();
            } finally {
                for (Class<?> c : copies) {
                    show(c, definedName(c).substring(SURROGATE_BINARY.length()));
                }
            }
        }
    }

    /** What {@link #asDefined} runs. */
    @FunctionalInterface
    interface Action<T, E extends Throwable> {
        T run() throws E;
    }

    /**
     * Whether a JDK class (by internal name) runs inside the sandbox, as a copy named under {@link #SURROGATE}: its
     * fields are locations and its locks, parks and compare-and-sets are steps, like the guest's own. A class
     * goes with its nested classes. Copied by {@link JdkClasses}, stood in for from {@link #REPLACEMENT}, or brought
     * inside by the scenario (java and javax classes, but not javax.net's).
     */
    boolean hasSurrogate(String internalName) {
        return switch (JdkClasses.kind(internalName)) {
            case SURROGATE -> true;
            case STAND_IN -> replaced(internalName);
            default -> (internalName.startsWith("java/")
                            || internalName.startsWith("javax/") && !internalName.startsWith("javax/net/"))
                    && scopes.is(JdkScopes.OWN_COPY, internalName);
        };
    }

    /**
     * Whether a surrogate (by its own name) is a copy rewritten as the program is ({@link JdkClasses#asProgram}): the
     * JDK's client code that meets the world as the program does, {@code java.net.http}.
     */
    static boolean asProgram(String surrogateName) {
        String jdk = jdkName(surrogateName);
        return jdk != null && JdkClasses.kind(jdk) == JdkClasses.Kind.SURROGATE && JdkClasses.asProgram(jdk);
    }

    /**
     * Whether a stand-in (by its surrogate name) is written as a program is, and rewritten like one: the references and
     * the asynchronous channels, whose monitors, waits and threads are the run's. The others call the machine directly.
     */
    static boolean standInAsProgram(String surrogateName) {
        String jdk = jdkName(surrogateName);
        return jdk != null && JdkClasses.kind(jdk) == JdkClasses.Kind.STAND_IN && JdkClasses.asProgram(jdk);
    }

    /** The JDK class's internal name of a surrogate (by its own name), any other class's as it is. */
    static String realName(String internalName) {
        return internalName.startsWith(SURROGATE) ? internalName.substring(SURROGATE.length()) : internalName;
    }

    /** The JDK class's internal name of a surrogate (by its own name), or null if it isn't one. */
    private static String jdkName(String surrogateName) {
        return surrogateName.startsWith(SURROGATE) ? surrogateName.substring(SURROGATE.length()) : null;
    }

    /**
     * Whether a JDK class (by internal name) is replaced, always, by a stand-in of the sandbox's own ({@link
     * JdkClasses#standIn}): loaded inside under the JDK class's surrogate name, from {@link #REPLACEMENT}.
     */
    static boolean replaced(String internalName) {
        String standIn = JdkClasses.standIn(internalName);
        return standIn != null && standIn.startsWith(JdkClasses.REPLACEMENT);
    }

    /**
     * A class file of the run's made by someone else (a library's generated class, a proxy) naming JDK classes the run copies by the JDK's names, as a copy shows them: renamed to the copies.
     * Null if it names none.
     */
    byte[] copiesNamed(byte[] classFile) {
        ClassReader reader = new ClassReader(classFile);
        SurrogateNames names = new SurrogateNames(this);
        boolean[] renamed = {false};
        org.objectweb.asm.commons.Remapper counting = new org.objectweb.asm.commons.Remapper() {
            @Override
            public String map(String internalName) {
                String n = names.map(internalName);
                renamed[0] |= !n.equals(internalName);
                return n;
            }
        };
        org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(0);
        reader.accept(new org.objectweb.asm.commons.ClassRemapper(writer, counting), 0);
        return renamed[0] ? writer.toByteArray() : null;
    }

    /** The class a run's loader is defining from its own rewritten bytes, on this thread, if any. */
    private static final ThreadLocal<String> OWN_DEFINITION = new ThreadLocal<>();

    /**
     * Every class defined in a run's loader, or a loader below one, from bytes the program didn't have rewritten (a
     * library's generated classes, by whatever means it defines them; {@code Proxy}'s classes): the JDK classes they
     * name by the JDK's names, which a copy shows, renamed to the run's copies ({@link #copiesNamed}). Not hidden
     * classes, which no transformer sees ({@link LinkageRt#metafactory} for lambdas). Put in place by the host agent.
     */
    public static final java.lang.instrument.ClassFileTransformer OTHERS_CLASSES =
            new java.lang.instrument.ClassFileTransformer() {
                @Override
                public byte[] transform(
                        ClassLoader loader,
                        String className,
                        Class<?> redefined,
                        java.security.ProtectionDomain domain,
                        byte[] classFile) {
                    if (redefined != null || className == null || className.equals(OWN_DEFINITION.get())) {
                        return null;
                    }
                    Loader run = runsLoader(loader);
                    if (run == null) {
                        return null;
                    }
                    try {
                        ClassReader reader = new ClassReader(classFile);
                        if (SiteRewriter.isRewritten(reader)) {
                            return null;
                        }
                        if (nz.rd.determino.internal.engine.Engine.current() != null
                                && SiteRewriter.isGuest(className)
                                && !"java/lang/reflect/Proxy".equals(reader.getSuperName())) {
                            return run.program().defined(classFile, run, name -> has(loader, className, name));
                        }
                        return run.program().copiesNamed(classFile);
                    } catch (RuntimeException e) {
                        return null; // Not a class file ASM reads: defined as it is, as before.
                    }
                }
            };

    /**
     * Whether a class loader of the program's own has a class, by its file: asked as the JVM asks it, with no switching. A
     * loader that doesn't show the file of the class it is defining either (it makes them in memory) can't be asked, and
     * is taken to have it.
     */
    private static boolean has(ClassLoader loader, String defining, String internalName) {
        nz.rd.determino.internal.engine.Ctx c = nz.rd.determino.internal.engine.Engine.current();
        ClassInit init = Machine.of(c).classInit;
        init.clinit(c, 1, null);
        try {
            return loader.getResource(internalName + ".class") != null
                    || loader.getResource(defining + ".class") == null;
        } catch (RuntimeException e) {
            return true;
        } finally {
            init.clinit(c, -1, null);
        }
    }

    /**
     * The run's loader whose program a class is of, rewritten as that program's are: a class that the run's loader
     * defined, or that a class loader of the program's own did ({@link #runsLoader}). Null for a class outside the run.
     */
    public static Loader loaderOf(Class<?> c) {
        ClassLoader l = c.getClassLoader();
        return l instanceof Loader run ? run : l == null ? null : runsLoader(l);
    }

    /** The binary name the sites of a class's fields give it: its own ({@link #definedName}), or one for that class alone. */
    static String fieldOwner(Class<?> c) {
        Loader run = loaderOf(c);
        return run == null ? c.getName() : run.nameOf(c);
    }

    /**
     * The run's loader whose program a class of {@code loader}'s is of: itself or, for a class loader of the program's
     * own, the one among its parents, or the one that defined that loader's class (its parents may be others: Rhino's looks
     * classes up in the program by itself), or the one it was made in ({@link RunParent}). Null for the host's.
     */
    public static Loader runsLoader(ClassLoader loader) {
        for (ClassLoader l = loader; l != null; l = l.getParent()) {
            if (l instanceof Loader run) {
                return run;
            }
            if (l.getClass().getClassLoader() instanceof Loader run) {
                return run;
            }
            if (l instanceof RunParent p) {
                return p.run;
            }
        }
        return null;
    }

    // The classes' bytes.

    /** How many times {@link #classFile} has read each class: for tests. */
    final Map<String, Integer> classFilesRead;

    private final Map<String, java.security.ProtectionDomain> domains = new ConcurrentHashMap<>();

    /**
     * Where a class of the program's came from, as {@code getProtectionDomain().getCodeSource()} gives it: the entry of
     * its class path. Null, a class loader's own default, for a copy or a class that isn't in a directory or a jar.
     */
    private java.security.ProtectionDomain domainOf(String name) {
        String file = name.replace('.', '/') + ".class";
        URL found = name.startsWith(SURROGATE_BINARY) ? null : source.getResource(file);
        String url = found == null ? "" : found.toString();
        if (!url.endsWith(file)) {
            return null;
        }
        String entry = url.substring(0, url.length() - file.length());
        String location = entry.startsWith("jar:") && entry.endsWith("!/")
                ? entry.substring("jar:".length(), entry.length() - "!/".length())
                : entry;
        return domains.computeIfAbsent(location, l -> {
            try {
                return new java.security.ProtectionDomain(
                        new java.security.CodeSource(new URL(l), (java.security.cert.Certificate[]) null), null);
            } catch (java.net.MalformedURLException e) {
                return new java.security.ProtectionDomain(null, null);
            }
        });
    }

    /** The class file of a guest class or of a surrogate (the JDK's own bytes, or a stand-in's, under the surrogate's name), or null. */
    byte[] classFile(String internalName) throws IOException {
        // As loading is (Loader.loadClass), reading is the sandbox's work, done once per program.
        boolean hidden = HostRt.ioHidden();
        try {
            return readClassFile(internalName);
        } finally {
            HostRt.ioShown(hidden);
        }
    }

    private byte[] readClassFile(String internalName) throws IOException {
        classFilesRead.merge(internalName, 1, Integer::sum);
        if (!internalName.startsWith(SURROGATE)) {
            // determino's own guest classes from here: the program's loader may not see them (one with no parent), or
            // may see another version's.
            ClassLoader from = internalName.startsWith("nz/rd/determino/") ? Program.class.getClassLoader() : source;
            try (InputStream in = from.getResourceAsStream(internalName + ".class")) {
                return in == null ? null : in.readAllBytes();
            }
        }
        // The JDK's own class files and the sandbox's stand-ins, the same for every program in this JVM: read once
        // (every program's rewriter reads each class it calls into, and rewrites the surrogates). Callers only read
        // them. Held softly: memory pressure may drop them, and they are read again.
        var held = JDK_CLASS_FILES.get(internalName);
        byte[] bytes = held == null ? null : held.get();
        if (bytes == null) {
            bytes = jdkClassFile(internalName);
            JDK_CLASS_FILES.put(internalName, new java.lang.ref.SoftReference<>(bytes == null ? NO_CLASS_FILE : bytes));
        } else if (bytes == NO_CLASS_FILE) {
            bytes = null;
        }
        return bytes;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, java.lang.ref.SoftReference<byte[]>>
            JDK_CLASS_FILES = new java.util.concurrent.ConcurrentHashMap<>();

    /** How many times a JDK class file (or stand-in's) was read from the JDK, not {@link #JDK_CLASS_FILES}: for tests. */
    static final java.util.concurrent.atomic.AtomicInteger JDK_CLASS_FILE_READS =
            new java.util.concurrent.atomic.AtomicInteger();

    /** {@link #JDK_CLASS_FILES}' mark for a class the JDK hasn't. */
    private static final byte[] NO_CLASS_FILE = new byte[0];

    /** A surrogate's class file as the JDK or the sandbox's stand-ins have it ({@link #classFile}), or null. */
    private static byte[] jdkClassFile(String internalName) throws IOException {
        JDK_CLASS_FILE_READS.incrementAndGet();
        if (replaced(internalName.substring(SURROGATE.length()))) {
            try (InputStream in = Program.class
                    .getClassLoader()
                    .getResourceAsStream(REPLACEMENT + internalName.substring(SURROGATE.length()) + ".class")) {
                return in == null ? null : in.readAllBytes();
            }
        }
        if (internalName.startsWith(SURROGATE)) {
            String file = internalName.substring(SURROGATE.length()) + ".class";
            InputStream in = Object.class.getResourceAsStream("/" + file);
            if (in == null) {
                in = ClassLoader.getPlatformClassLoader().getResourceAsStream(file); // java.sql and the other modules
            }
            try (InputStream i = in) {
                return i == null ? null : i.readAllBytes();
            }
        }
        return null;
    }

    /** A class's rewritten bytes, or null if it isn't the guest's: rewritten the first time anyone asks. */
    byte[] guestClass(String name) {
        String internal = name.replace('.', '/');
        if (!SiteRewriter.isGuest(internal)) {
            return null;
        }
        byte[] bytes = rewritten.get(name);
        if (bytes == null) {
            byte[] casts = Casts.classFile(internal);
            if (casts != null) {
                rewritten.put(name, casts);
                return casts;
            }
            try {
                byte[] original = classFile(internal);
                if (original == null) {
                    return null;
                }
                synchronized (rewriter) {
                    // Runs made at once (a search on several threads) may both ask first: one rewrites, both get it.
                    bytes = rewritten.get(name);
                    if (bytes == null) {
                        bytes = rewriter.rewrite(original);
                        rewritten.put(name, bytes);
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return bytes;
    }

    /**
     * A class the program defines at run time from bytes (a class loader's {@code defineClass}, a hidden class),
     * rewritten like the classes it loads, every time. Bytes that aren't a class file, or not the program's, are
     * given back as they are (defineClass refuses them as it would have).
     */
    byte[] defined(byte[] classFile, Loader loader, java.util.function.Predicate<String> definer) {
        String name;
        try {
            name = new ClassReader(classFile).getClassName();
        } catch (RuntimeException e) {
            return classFile;
        }
        if (!SiteRewriter.isGuest(name)) {
            return classFile;
        }
        synchronized (rewriter) {
            if (definedBytes.get(classFile) != null) {
                return classFile;
            }
            // Its fields' sites name it by its class file's name, the file's hash, and how many times the run has
            // defined that file: the same in every run, and never another class's.
            String base = name.replace('/', '.') + "/" + Integer.toHexString(Arrays.hashCode(classFile));
            int n = loader.definitions.merge(base, 1, Integer::sum);
            byte[] bytes = rewriter.rewriteDefined(classFile, n == 1 ? base : base + "." + n, definer);
            definedBytes.computeIfAbsent(bytes, () -> Boolean.TRUE);
            return bytes;
        }
    }

    /** A fresh set of the program's classes: the guest's defined here, child first; the JDK's and determino's shared. */
    Loader newLoader() {
        loadersMade.incrementAndGet();
        return new Loader();
    }

    // The concurrent-use check.

    /**
     * Whether some class of this program's may be {@code concurrentUse=REPORTED}, so that its runs keep the clocks the
     * check needs ({@code ConcurrentUse}): all but those whose USER layer gives {@code concurrentUse(**)=EXPLORED}, the
     * check off everywhere, with no REPORTED rule of its own.
     */
    final boolean usesChecked;

    private static boolean usesChecked(Rewriting rewriting) {
        boolean everywhereExplored = false;
        for (Rewriting.TreatmentRule r : rewriting.treatments()) {
            if (r.option() != nz.rd.determino.Option.CONCURRENT_USE) {
                continue;
            }
            if (r.value() == nz.rd.determino.Treatment.ConcurrentUse.REPORTED) {
                return true;
            }
            everywhereExplored |= r.scope() != null && r.scope().everything();
        }
        return !everywhereExplored;
    }

    /**
     * Whether some class is treated so that threads may share its fields with no step and no report: the USER layer has
     * said not to step inside it, or not to check its concurrent use. Its code then does what no step tells a search.
     */
    final boolean sharesUnseen;

    private static boolean sharesUnseen(Rewriting rewriting) {
        java.util.Set<Object> inside = new java.util.HashSet<>();
        for (Rewriting.TreatmentRule r : rewriting.treatments()) {
            if (r.option() == nz.rd.determino.Option.STEPS && r.value() == nz.rd.determino.Treatment.Steps.INSIDE) {
                inside.add(String.valueOf(r.scope()));
            }
        }
        for (Rewriting.TreatmentRule r : rewriting.treatments()) {
            if (!inside.contains(String.valueOf(r.scope()))
                    && (r.option() == nz.rd.determino.Option.STEPS
                            || r.value() == nz.rd.determino.Treatment.ConcurrentUse.EXPLORED)) {
                return true;
            }
        }
        return false;
    }

    // Reusing classes from one run to the next.

    /**
     * A run's classes come from an earlier run that ended cleanly, their statics set back to their defaults
     * ({@link LoaderReset}), instead of being defined again. On by default; {@code -Ddetermino.internal.reuseClasses=false}
     * turns it off.
     */
    static final boolean REUSE = SystemProperties.flag(SystemProperties.INTERNAL_REUSE_CLASSES, true);

    /** {@link #REUSE}, or what a test set in its place. */
    static volatile boolean reuse = REUSE;

    /**
     * Whether this program's runs reuse classes ({@link #reuse}, when it was made, until a check finds a reused run
     * that differs: {@link #verifyReuse}). It changes nothing in how classes are rewritten: every run calls its
     * classes' static initialisers, the JDK copies' too ({@link #unsteppedInitialisers}), reused or not.
     */
    volatile boolean reuseClasses;

    /** At most this many idle loaders are kept for a program, for each key ({@link #takeLoader}). */
    private static final int MAX_IDLE = 8;

    /**
     * At most this many are kept for a program, for all its keys together: those of the keys used longest ago go
     * first. A suite whose every test sets a property of its own has as many keys as tests.
     */
    static final int MAX_IDLE_IN_ALL = 64;

    /**
     * Loaders whose run is over and that were made fresh for the next ({@link #giveBack}), by what the JVM-run
     * initialisers of their classes may have captured ({@link #takeLoader}'s key): a loader goes only to a run that
     * would have them capture the same. In the order the keys were last used; no key has none. Guarded by itself.
     */
    private final java.util.LinkedHashMap<Object, java.util.ArrayDeque<Loader>> idle =
            new java.util.LinkedHashMap<>(16, 0.75f, true);

    /** An idle loader under {@code key}, no longer in {@link #idle}, or null. */
    private Loader takeIdle(Object key) {
        synchronized (idle) {
            java.util.ArrayDeque<Loader> pool = idle.get(key);
            if (pool == null) {
                return null;
            }
            Loader l = pool.pollFirst();
            if (pool.isEmpty()) {
                idle.remove(key);
            }
            return l;
        }
    }

    /** Puts {@code l} in {@link #idle}, and leaves to the collector what is then too many. */
    private void keepIdle(Loader l) {
        synchronized (idle) {
            java.util.ArrayDeque<Loader> pool = idle.computeIfAbsent(l.poolKey, k -> new java.util.ArrayDeque<>());
            if (pool.size() < MAX_IDLE) {
                pool.addFirst(l);
            }
            if (idleLoaders() > MAX_IDLE_IN_ALL) {
                var oldest = idle.values().iterator();
                java.util.ArrayDeque<Loader> from = oldest.next();
                from.pollLast();
                if (from.isEmpty()) {
                    oldest.remove();
                }
            }
        }
    }

    /** How many loaders are kept for runs to come. */
    int idleLoaders() {
        synchronized (idle) {
            int n = 0;
            for (java.util.ArrayDeque<Loader> pool : idle.values()) {
                n += pool.size();
            }
            return n;
        }
    }

    /** How many loaders were made, taken again from {@link #idle}, and dropped at a run's end; how many classes defined. */
    final java.util.concurrent.atomic.AtomicLong loadersMade = new java.util.concurrent.atomic.AtomicLong(),
            loadersReused = new java.util.concurrent.atomic.AtomicLong(),
            loadersDropped = new java.util.concurrent.atomic.AtomicLong(),
            classesDefined = new java.util.concurrent.atomic.AtomicLong();

    /** Why loaders were dropped rather than given back, and how many times each. */
    final Map<String, Integer> dropped = new ConcurrentHashMap<>();

    /** Why loaders were made for runs that couldn't reuse one (with reuse on), and how many times each. */
    final Map<String, Integer> notReusable = new ConcurrentHashMap<>();

    /** Why a run doesn't reuse classes when the program doesn't: not counted. */
    static final String OFF = "reuse is off";

    /** Turns {@link #REUSE} on or off for programs made from now on, whatever the property says: for tests. */
    public static void reuseClasses(boolean on) {
        reuse = on;
    }

    /** Whether programs made from now on reuse classes ({@link #reuseClasses(boolean)}): for tests, to put it back. */
    public static boolean reusesClasses() {
        return reuse;
    }

    /** How many classes this program's loaders have defined, in all. */
    public long classesDefined() {
        return classesDefined.get();
    }

    /**
     * How its loaders have been used: made, reused, dropped at a run's end (and why), and made for a run that couldn't
     * reuse one (and why). For tests and measurements.
     */
    public String loaderCounts() {
        return "made " + loadersMade + ", reused " + loadersReused + ", idle " + idleLoaders() + ", dropped "
                + loadersDropped + " " + dropped + ", not reusable " + notReusable;
    }

    /** How many loaders were made. */
    public long loadersMade() {
        return loadersMade.get();
    }

    /** How many loaders were reused. */
    public long loadersReused() {
        return loadersReused.get();
    }

    /**
     * A set of the program's classes for a run's node: one an earlier run gave back, made fresh, if {@code whyNot} is
     * null and there is one under {@code key}; else a new one, which the run won't give back if {@code whyNot} says why.
     * {@code key} is what the JVM-run initialisers of the node's classes may capture (the processors, the time zone, the
     * locale, the node's properties): a static final set from one of them, which the reset leaves, then never goes to
     * a run that would set it otherwise.
     */
    Loader takeLoader(String whyNot, Object key) {
        key = java.util.Objects.requireNonNullElse(key, "");
        if (whyNot == null) {
            Loader l = takeIdle(key);
            if (l != null) {
                loadersReused.incrementAndGet();
                l.reused = true;
                return l;
            }
        } else if (!whyNot.equals(OFF)) {
            notReusable.merge(whyNot, 1, Integer::sum);
        }
        Loader l = newLoader();
        l.reusable = whyNot == null;
        l.poolKey = key;
        return l;
    }

    /**
     * A run is over with {@code l}: kept for another, made fresh ({@link LoaderReset}), if {@code clean} (the run left
     * nothing running) and its classes may be used again ({@link ClassReuse}); else left to the collector.
     */
    void giveBack(Loader l, boolean clean) {
        if (!l.reusable) {
            return;
        }
        String why = !clean ? "the run left a thread running" : classReuse.whyNot(l);
        if (why == null) {
            why = l.reset.reset(l);
        }
        if (why != null) {
            l.reusable = false;
            loadersDropped.incrementAndGet();
            dropped.merge(why, 1, Integer::sum);
        } else {
            keepIdle(l);
        }
    }

    // Checking that a run on reused classes is the run a new loader gives.

    /** Set on the thread that runs a check ({@link #verifyReuse}): the run takes new loaders. */
    private static final ThreadLocal<Boolean> FRESH = new ThreadLocal<>();

    /** Whether the last run on this thread had a reused loader, told when it was over ({@link Nodes#giveBack}). */
    private static final ThreadLocal<Boolean> RAN_REUSED = new ThreadLocal<>();

    /** How many runs on reused loaders there have been, and how many were checked. */
    private final java.util.concurrent.atomic.AtomicLong reusedRuns = new java.util.concurrent.atomic.AtomicLong(),
            reuseChecks = new java.util.concurrent.atomic.AtomicLong();

    /**
     * The labels a run on new loaders has given, or a check has confirmed: a run on reused classes with any other
     * label is checked, so that no outcome is reported on reused classes alone. Up to {@link #LABELS_CHECKED}, then
     * only sampling, for a program whose every run is another label.
     */
    private final java.util.Set<String> labelsChecked = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static final int LABELS_CHECKED = 256;

    /** Why reuse was turned off for this program, or null. */
    private volatile String reuseOff;

    /**
     * Whether the run whose body is being made on this thread checks a reused one ({@link #verifyReuse}): its
     * machine is then to take new loaders ({@link #freshClasses}).
     */
    public static boolean checking() {
        return FRESH.get() != null;
    }

    /** {@code m}'s run takes new loaders, and gives them back to no one: it checks a run on reused ones. */
    public static void freshClasses(Machine m) {
        m.world.nodes.fresh = true;
    }

    /** A run on this thread is over: whether any of its loaders was reused. */
    static void ranOnReused(boolean reused) {
        RAN_REUSED.set(reused);
    }

    /** How many runs on reused loaders were checked against a new loader ({@link #verifyReuse}): for tests. */
    public long reuseChecks() {
        return reuseChecks.get();
    }

    /** The labels runs on new loaders have given or checks confirmed ({@link #verifyReuse}): for tests. */
    public java.util.Set<String> labelsChecked() {
        return java.util.Set.copyOf(labelsChecked);
    }

    /** Why reuse was turned off for this program, after a check found a difference; else null. */
    public String reuseOff() {
        return reuseOff;
    }

    /**
     * After a run on this thread ({@code ran}): if it ran on a reused loader, and it is one of those checked (the
     * 1st, 2nd, 4th, 8th ... 128th such run, then every 256th), or its label is one no run on new loaders has given
     * yet ({@link #labelsChecked}), or it lost control, the same schedule is run again on
     * new loaders ({@code again}) and the two compared: label, steps, trace and output. A run on reused classes
     * should be the run a new loader gives; what a reset can't reach (a cache of the real JDK's keyed by a class or
     * loader that isn't cleared; a thread outside JDK code started in an earlier run) would make it another.
     * {@code Scenario.run(Oracle)}, a search's runs and {@code Cluster.run} are checked so, against one count. On a
     * difference reuse is turned off for this program for good, one line says why, and the new loader's outcome is the
     * one returned.
     */
    public nz.rd.determino.run.Outcome verifyReuse(
            nz.rd.determino.run.Outcome ran, java.util.function.Supplier<nz.rd.determino.run.Outcome> again) {
        Boolean reused = RAN_REUSED.get();
        RAN_REUSED.remove();
        if (reused == null || !reused) {
            if (labelsChecked.size() < LABELS_CHECKED) {
                labelsChecked.add(ran.label()); // Made on new loaders: as a check's run is.
            }
            return ran;
        }
        long n = reusedRuns.incrementAndGet();
        boolean lost = ran.kind() == nz.rd.determino.run.Outcome.Kind.LOST_CONTROL;
        boolean newLabel = labelsChecked.size() < LABELS_CHECKED && labelsChecked.add(ran.label());
        if (!lost && !newLabel && !(n <= 256 ? Long.bitCount(n) == 1 : n % 256 == 0)) {
            return ran;
        }
        reuseChecks.incrementAndGet();
        nz.rd.determino.run.Outcome fresh;
        FRESH.set(Boolean.TRUE);
        try {
            fresh = again.get();
        } finally {
            FRESH.remove();
            RAN_REUSED.remove();
        }
        String difference =
                lost ? "it lost control (" + ran.detail() + ")" : difference("label", ran.label(), fresh.label());
        if (difference == null) {
            difference = difference("steps", ran.steps(), fresh.steps());
        }
        if (difference == null) {
            difference = difference("trace", ran.traceHash(), fresh.traceHash());
        }
        if (difference == null) {
            difference = difference("output", ran.output(), fresh.output());
        }
        if (difference == null) {
            return ran;
        }
        if (reuseClasses) {
            reuseClasses = false;
            synchronized (idle) {
                idle.clear();
            }
            synchronized (SHARED) { // Scenarios made from now on get a program of their own, with reuse on.
                SHARED.values().remove(this);
            }
            reuseOff = "a run on reused classes differed from the same schedule on new ones: " + difference;
            System.err.println("determino: class reuse turned off for this program: " + reuseOff);
        }
        return fresh;
    }

    private static String difference(String what, Object reused, Object fresh) {
        return java.util.Objects.equals(reused, fresh)
                ? null
                : what + " " + clip(reused) + " on reused classes, " + clip(fresh) + " on new ones";
    }

    private static String clip(Object o) {
        String s = String.valueOf(o);
        return s.length() > 80 ? s.substring(0, 80) + "..." : s;
    }

    public final class Loader extends ClassLoader {
        /** The run this loader's classes belong to, for code found running where it shouldn't. */
        volatile Machine machine;
        /** Its copies of StreamSupport and the common pool's helpers, for {@link CommonPoolRt.Copies}, made when first needed. */
        Object copies;
        /** Classes the program defined at run time from bytes ({@link Program#defined}), by the name their fields' sites give them. */
        final Map<String, Class<?>> definedClasses = new ConcurrentHashMap<>();
        /** The names of {@link #definedClasses}, by class. */
        final Map<Class<?>, String> definedNames = new ConcurrentHashMap<>();
        /** Its classes' sites that are linked as they run ({@link Memory#linked}), by the id in their code. */
        final Map<Integer, Memory.Linked> linked = new ConcurrentHashMap<>();
        /** Its field sites' handles, by site id ({@link Memory#access}): kept from run to run with its classes. */
        Memory.Access[] accesses = new Memory.Access[0];
        /** How many times the run has defined each class file (by {@link Program#defined}'s name for it). */
        final Map<String, Integer> definitions = new ConcurrentHashMap<>();

        /** The class a field site names: one the program defined at run time, or one this loader finds by name. */
        Class<?> owner(String name) throws ClassNotFoundException {
            Class<?> c = definedClasses.get(name);
            return c != null ? c : Class.forName(name, false, this);
        }

        /** The name fields' sites give a class: the one it registered itself under, if the program defined it. */
        String nameOf(Class<?> c) {
            String name = definedNames.get(c);
            if (name == null && c.getClassLoader() != this) {
                // The JVM's own initialisation registers it (ClassesRt.classDefined), and does nothing else.
                try {
                    MethodHandles.privateLookupIn(c, MethodHandles.lookup()).ensureInitialized(c);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
                name = definedNames.get(c);
            }
            if (name == null && c.getClassLoader() != this) {
                // One the rewriter didn't see: a name no other class has.
                name = c.getName() + "/@" + definedNames.size();
                register(name, c);
            }
            return name != null ? name : definedName(c);
        }

        /** Records a class the program defined, under its sites' name ({@link ClassesRt#classDefined}). */
        void register(String name, Class<?> c) {
            definedClasses.put(name, c);
            definedNames.put(c, name);
        }

        /** Every class this loader has defined, in order: whose statics the run's collector starts from. */
        final List<Class<?>> defined = new CopyOnWriteArrayList<>();

        /** Whether its run may give it back for another ({@link #giveBack}): taken so, and nothing has made it unsafe. */
        volatile boolean reusable;
        /** The key it was made under ({@link #takeLoader}): it goes back to that key's pool. */
        Object poolKey;

        /** Whether a run has taken it from {@link #idle}: its classes were an earlier run's. */
        volatile boolean reused;
        /** How its classes' statics are set back to their defaults. */
        final LoaderReset reset = new LoaderReset();
        /** How far {@link ClassReuse} has looked at its classes. */
        final ClassReuse.Seen seen = new ClassReuse.Seen();
        /** The copies of JDK classes this loader has defined ({@link Program#isCopy}), each with its surrogate name. */
        final Map<Class<?>, String> surrogateNames = new ConcurrentHashMap<>();

        /** The makers of the proxies this run's values cross seams as ({@link SeamProxy}), by their interfaces. */
        final Map<List<Class<?>>, SeamProxy.Maker> seamProxies = new ConcurrentHashMap<>();

        /** Held while copies show their surrogate names ({@link Program#asDefined}). */
        static final Object RENAMING = new Object();

        Loader() {
            // Unnamed: see the comment on hasSurrogate.
            super(null, Program.class.getClassLoader());
        }

        /**
         * The program's resources of that name: not those of an agent's jar, which the JVM puts at the end of the class
         * path, determino's own among them (in a file of another name each time).
         */
        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            List<URL> found = new java.util.ArrayList<>();
            if (hasOwnResources(name)) {
                found.addAll(Collections.list(source.getResources(name)));
            }
            Set<String> seen = new java.util.HashSet<>();
            found.forEach(url -> seen.add(url.toString()));
            for (URL url : Collections.list(super.getResources(name))) {
                if (seen.add(url.toString())) {
                    found.add(url);
                }
            }
            found.removeIf(url -> ClassPath.isAgents(source, url));
            return Collections.enumeration(found);
        }

        /**
         * Whether to ask the loader the program's classes come from, before this one's parent, determino's: another, when
         * the program was given with a class path of its own.
         */
        private boolean hasOwnResources(String name) {
            return source != null && source != getParent() && !name.startsWith(SURROGATE_SERVICES);
        }

        @Override
        public URL getResource(String name) {
            URL first = hasOwnResources(name) ? source.getResource(name) : null;
            if (first == null) {
                first = super.getResource(name);
            }
            if (first == null || !ClassPath.isAgents(source, first)) {
                return first;
            }
            try {
                Enumeration<URL> rest = getResources(name);
                return rest.hasMoreElements() ? rest.nextElement() : null;
            } catch (IOException e) {
                return null; // As the JDK's does.
            }
        }

        private static final String SURROGATE_SERVICES = "META-INF/services/" + SURROGATE.replace('/', '.');

        /**
         * A ServiceLoader for a surrogate JDK interface (the surrogate DriverManager loading {@code java.sql.Driver}s once
         * {@code java.sql} is inside) asks for a file named after the surrogate: the providers are listed under the
         * interface's own name.
         */
        @Override
        protected URL findResource(String name) {
            return name.startsWith(SURROGATE_SERVICES)
                    ? getParent().getResource("META-INF/services/" + name.substring(SURROGATE_SERVICES.length()))
                    : null;
        }

        @Override
        protected Enumeration<URL> findResources(String name) throws IOException {
            return name.startsWith(SURROGATE_SERVICES)
                    ? getParent().getResources("META-INF/services/" + name.substring(SURROGATE_SERVICES.length()))
                    : Collections.emptyEnumeration();
        }

        /**
         * A class by its name: the program's, defined here; any other, the parent's. A copy of a JDK class, defined
         * under its surrogate name, shows the JDK's ({@link #show}). The JDK's name stays the JDK's own class here: the
         * JVM links by the name it asks for, and the sandbox and the JDK's code outside ask by the JDK's name for the
         * host's class. The program's own {@code loadClass} and {@code Class.forName} of a JDK name the run copies
         * give the copy ({@link ClassesRt#loadClass}, {@link ClassesRt#forName}).
         */
        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            // Loading is the sandbox's work, not the run's: the streams it reads bytes through take no part in it.
            boolean hidden = HostRt.ioHidden();
            try {
                return load(name, resolve);
            } finally {
                HostRt.ioShown(hidden);
            }
        }

        private Class<?> load(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c == null) {
                    byte[] bytes = guestClass(name);
                    if (bytes == null) {
                        c = getParent().loadClass(name);
                        if (c.getClassLoader() == getParent()
                                && getParent().getResource(name.replace('.', '/') + ".class") == null) {
                            // The host's: generated there, by the program's libraries outside a run. A run generates its own.
                            throw new ClassNotFoundException(name);
                        }
                    } else {
                        OWN_DEFINITION.set(name.replace('.', '/'));
                        try {
                            c = defineClass(name, bytes, 0, bytes.length, domainOf(name));
                        } finally {
                            OWN_DEFINITION.remove();
                        }
                    }
                    if (bytes != null && name.startsWith(SURROGATE_BINARY)) {
                        surrogateNames.put(c, name);
                        show(c, name.substring(SURROGATE_BINARY.length()));
                    }
                    if (bytes != null) {
                        classesDefined.incrementAndGet();
                        defined.add(c);
                    }
                }
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
        }

        /**
         * A class of the sandbox's own for this loader's values ({@link SeamProxy}), defined from {@code bytes} the
         * first time it is asked for: not rewritten, nor counted among the program's classes, whose statics a reused
         * loader resets.
         */
        Class<?> defineOwn(String name, java.util.function.Supplier<byte[]> bytes) {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c == null) {
                    byte[] b = bytes.get();
                    OWN_DEFINITION.set(name.replace('.', '/'));
                    try {
                        c = defineClass(name, b, 0, b.length);
                    } finally {
                        OWN_DEFINITION.remove();
                    }
                }
                return c;
            }
        }

        Program program() {
            return Program.this;
        }

        /** The class if this loader has defined it already, else null: asking loads nothing. */
        public Class<?> loaded(String name) {
            return findLoadedClass(name);
        }
    }
}
