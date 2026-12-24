package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;
import nz.rd.determino.internal.jdk.JdkClasses;
import nz.rd.determino.internal.scope.JdkScopes;
import nz.rd.determino.internal.scope.ScopeKey;
import nz.rd.determino.internal.scope.Treatment;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The lists that were each their own code ({@code Program}'s always-inside, quiet, logging and common-pool classes,
 * {@code JdkPolicy}'s pure and synchronising classes, {@code Jmm}'s JDK-owned classes, the loop rules) moved into
 * one scope table with no change: the old code, kept here as it was, gives the same answer as the table for every
 * class of the running JDK, under several sets of JDK classes UNDER_TEST, and for random loop rules. ({@code pkg.**},
 * which named no class then, is a tree now: not compared.)
 */
class ScopeTableEquivalenceTest {
    private static List<String> jdk;

    @BeforeAll
    static void jdkClasses() throws IOException {
        FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
        List<String> names = new ArrayList<>();
        try (Stream<Path> modules = Files.list(jrt.getPath("/modules"))) {
            for (Path module : modules.toList()) {
                try (Stream<Path> files = Files.walk(module)) {
                    files.map(p -> module.relativize(p).toString()).filter(n -> n.endsWith(".class") && !n.equals("module-info.class"))
                            .map(n -> n.substring(0, n.length() - ".class".length())).forEach(names::add);
                }
            }
        }
        // Names the JDK doesn't have that the old prefixes and packages still name or not.
        names.addAll(List.of("java/lang/ThreadX", "java/lang/RuntimeX", "java/util/RandomX", "java/util/Collections$SynchronizedX",
                "java/util/concurrent/x/Y", "java/util/stream/x/Y", "java/util/logging/x/Y", "javax/sql/X", "javax/net/X", "jdk/internal/misc/UnsafeX",
                "determino/surrogate/java/util/HashMap", "determino/surrogate/java/lang/Thread", "[Ljava/lang/Thread;", "java/util/HashMapX"));
        jdk = names;
        assert names.size() > 10_000;
    }

    private static final java.util.Set<String> REVIEWED_SINCE = java.util.Set.of(
            "java/util/WeakHashMap",
            "java/util/IntSummaryStatistics",
            "java/util/LongSummaryStatistics",
            "java/util/DoubleSummaryStatistics");

    /** {@code JdkPolicy}'s kinds, now whether a call synchronises and whether the class is reviewed. */
    @Test
    void callsIntoEveryJdkClassAsBefore() {
        for (String n : jdk) {
            Legacy.Kind old = Legacy.classify(n);
            boolean since = REVIEWED_SINCE.contains(n.contains("$") ? n.substring(0, n.indexOf('$')) : n); // So a call into it did.
            assertEquals(old != Legacy.Kind.PURE && !since, nz.rd.determino.internal.sandbox.JdkTable.E2026_12_TABLE.callSynchronises(n), n);
            assertEquals(old != Legacy.Kind.UNKNOWN || since, nz.rd.determino.internal.sandbox.JdkTable.E2026_12_TABLE.reviewed(n), n);
        }
    }

    private static final List<List<String>> LISTS = List.of(List.of(), nz.rd.determino.internal.edition.E2026_12.CONCURRENCY, nz.rd.determino.internal.edition.E2026_12.RACY_COLLECTIONS, nz.rd.determino.internal.edition.E2026_12.RACY_TEXT,
            List.of("java.util.stream.*"), List.of("java.util.concurrent.ForkJoinPool", "java.util.stream.Stream"),
            List.of("java.util.concurrent.*", "java.util.stream.*"), List.of("java.util.*"), List.of("java.util.HashMap$Node", "java.util.HashMap"),
            List.of("java.lang.Thread", "javax.sql.*"), List.of("java.util.concurrent.ForkJoinPool", "java.util.ArrayPrefixHelpers"),
            List.of("java.util.concurrent.*", "java.util.WeakHashMap", "java.util.logging.Logger"));

    /**
     * Not for java.util's group ({@code JdkScopes.JAVA_UTIL_SURROGATES}, always inside since), which the old code didn't
     * have: its classes are skipped.
     */
    @Test
    void programPlacesEveryJdkClassAsBefore() {
        List<Program> programs = new ArrayList<>();
        for (List<String> surrogates : LISTS) {
            // The concurrent-use check off, as the old code had none: concurrentUse(**)=EXPLORED.
            programs.add(new Program(
                    getClass().getClassLoader(),
                    Rewriting.NONE.withSurrogates(surrogates).withTreatments(List.of(new Rewriting.TreatmentRule(
                nz.rd.determino.Option.CONCURRENT_USE,
                nz.rd.determino.internal.scope.Scope.parse("**"),
                nz.rd.determino.Treatment.ConcurrentUse.EXPLORED)))));
        }
        for (int i = 0; i < LISTS.size(); i++) {
            List<String> surrogates = LISTS.get(i);
            Program p = programs.get(i);
            Legacy old = new Legacy(surrogates);
            for (String n : jdk) {
                if (inJavaUtilsGroup(n)) {
                    continue;
                }
                String where = n + " with " + surrogates;
                assertEquals(old.hasSurrogate(n), p.hasSurrogate(n), where);
                assertEquals(old.treatment(Program.SURROGATE + n), OldTreatments.of(p.view(Program.SURROGATE + n)), where);
                assertEquals(old.treatment(n), OldTreatments.of(p.view(n)), where);
                int dollar = n.indexOf('$');
                String outer = dollar < 0 ? n : n.substring(0, dollar);
                assertEquals(old.parallelHelper(outer), p.parallelHelper(outer), where);
                assertEquals(Legacy.isLogging(n), Program.isLogging(n), where);
            }
        }
    }

    private static boolean inJavaUtilsGroup(String n) {
        int dollar = n.indexOf('$');
        String outer = dollar < 0 ? n : n.substring(0, dollar);
        return JdkScopes.JAVA_UTIL_SURROGATES.get(JdkScopes.OWN_COPY, outer) != null;
    }

    @Test
    void dependencyOrderingOfJdkCopiesAsBefore() {
        for (String n : jdk) {
            for (String binary : List.of(n.replace('/', '.'), "determino.surrogate." + n.replace('/', '.'))) {
                assertEquals(binary.startsWith("determino.surrogate."), JdkTable.E2026_12_TABLE.ordersDependencies(binary), binary);
            }
        }
    }

    @Test
    void loopRulesTreatEveryLoopAsBefore() {
        Random random = new Random(42);
        String[] classes = {"a.b.C", "a.b.C$D", "a.b.E", "a.F", "a.b.c.G"};
        String[] methods = {"run", "go", "lambda$run$0"};
        for (int round = 0; round < 3000; round++) {
            List<String> spins = rules(random, classes, methods), working = rules(random, classes, methods), aggressive = rules(random, classes, methods);
            boolean heuristic = random.nextBoolean();
            LoopRules rules = new LoopRules(spins, working, aggressive, heuristic);
            for (String c : classes) {
                for (String m : methods) {
                    for (int line = 9; line <= 11; line++) {
                        for (int nth = -1; nth <= 2; nth++) {
                            LoopRules.Treat now = rules.treat(c, m, line, nth);
                            // A tie, which the old rules made work silently, is refused now (LoopRulesTest).
                            assertEquals(now == LoopRules.Treat.TIE ? LoopRules.Treat.WORK : now,
                                    Legacy.treat(spins, working, aggressive, heuristic, c, m, line, nth),
                                    rules + " at " + c + "#" + m + ":" + line + "[" + nth + "]");
                        }
                    }
                }
            }
        }
    }

    private static List<String> rules(Random random, String[] classes, String[] methods) {
        List<String> out = new ArrayList<>();
        for (int i = random.nextInt(4); i > 0; i--) {
            String c = classes[random.nextInt(classes.length)], m = methods[random.nextInt(methods.length)];
            out.add(switch (random.nextInt(5)) {
                case 0 -> c.substring(0, c.lastIndexOf('.') + 1) + "*";
                case 1 -> c + "#*";
                case 2 -> c + "#" + m;
                case 3 -> c + "#" + m + ":" + (9 + random.nextInt(3));
                default -> c + "#" + m + "[" + (1 + random.nextInt(2)) + "]";
            });
        }
        return out;
    }

    /** The code the table replaced, as it was (commit 1fd1c610). */
    private static final class Legacy {
        private final List<String> surrogates;
        private final boolean commonPoolInside;

        Legacy(List<String> surrogates) {
            this.surrogates = surrogates;
            this.commonPoolInside = listed("java.util.concurrent.ForkJoinPool");
        }

        private boolean listed(String name) {
            for (String s : surrogates) {
                if (s.endsWith(".*") ? name.startsWith(s.substring(0, s.length() - 1)) && name.indexOf('.', s.length() - 1) < 0
                        : name.equals(s) || name.startsWith(s + "$")) {
                    return true;
                }
            }
            return false;
        }

        private static final Set<String> STREAM_TYPES = Set.of("java/util/stream/BaseStream", "java/util/stream/Stream",
                "java/util/stream/IntStream", "java/util/stream/LongStream", "java/util/stream/DoubleStream", "java/util/stream/Collector");
        private static final Set<String> POOL_HELPERS = Set.of("java/util/ArraysParallelSortHelpers", "java/util/ArrayPrefixHelpers");

        boolean parallelHelper(String outer) {
            if (!commonPoolInside) {
                return false;
            }
            if (outer.startsWith("java/util/stream/") && outer.indexOf('/', "java/util/stream/".length()) < 0) {
                return !STREAM_TYPES.contains(outer);
            }
            return POOL_HELPERS.contains(outer);
        }

        private static final Set<String> QUIET = Set.of("java/util/HashMap", "java/util/HashSet", "java/util/LinkedHashMap",
                "java/util/LinkedHashSet", "java/util/Hashtable", "java/util/IdentityHashMap", "java/util/WeakHashMap",
                "java/util/concurrent/ConcurrentHashMap");

        /**
         * What {@code Program.isQuiet} and {@code JdkPolicy} gave of a class, as a treatment: a quiet copy is a copy not
         * stepped inside, whose calls are as the JDK's class's; any other class of the run's is stepped inside; a
         * class not the run's is the host's.
         */
        Treatment treatment(String internalName) {
            if (isQuiet(internalName)) {
                return Treatment.unstepped(true, classify(internalName.substring(Program.SURROGATE.length())) != Kind.PURE)
                        .unchecked(); // The old code had no concurrent-use check.
            }
            return internalName.startsWith(Program.SURROGATE) || ClassFacts.isGuest(internalName)
                    ? Treatment.UNDER_TEST
                    : Treatment.unstepped(false, classify(internalName) != Kind.PURE);
        }

        boolean isQuiet(String surrogateName) {
            if (!surrogateName.startsWith(Program.SURROGATE)) {
                return false;
            }
            String original = surrogateName.substring(Program.SURROGATE.length());
            int dollar = original.indexOf('$');
            String outer = dollar < 0 ? original : original.substring(0, dollar);
            if (parallelHelper(outer)) {
                return !listed(outer.replace('/', '.'));
            }
            if (!QUIET.contains(outer)) {
                return false;
            }
            String name = outer.replace('/', '.');
            for (String s : surrogates) {
                if (s.equals(name) || s.endsWith(".*") && name.startsWith(s.substring(0, s.length() - 1)) && name.indexOf('.', s.length() - 1) < 0) {
                    return false;
                }
            }
            return true;
        }

        /** What HttpURLConnection's client uses, besides its own classes. */
        private static final Set<String> URL_CLIENT =
                Set.of("sun/net/www/HeaderParser", "sun/net/www/MessageHeader", "sun/util/logging/PlatformLogger");

        private static final Set<String> ALWAYS = Set.of("java/util/concurrent/ThreadLocalRandom", "java/util/Timer", "java/util/TimerThread",
                "java/util/TaskQueue", "java/util/TimerTask", "java/io/PipedInputStream", "java/io/PipedOutputStream",
                "java/io/PipedReader", "java/io/PipedWriter", "java/sql/DriverManager", "java/sql/DriverInfo");

        static boolean isLogging(String internalName) {
            return internalName.startsWith("java/util/logging/") && internalName.indexOf('/', "java/util/logging/".length()) < 0;
        }

        boolean hasSurrogate(String internalName) {
            if (Program.asProgram(Program.SURROGATE + internalName)) {
                return true;
            }
            if (URL_CLIENT.contains(internalName.replaceFirst("\\$.*", ""))) {
                return true; // Inside since.
            }
            if (internalName.startsWith("javax/net/")) {
                return Program.replaced(internalName);
            }
            if (!internalName.startsWith("java/") && !internalName.startsWith("javax/")) {
                return false;
            }
            int dollar = internalName.indexOf('$');
            String outer = dollar < 0 ? internalName : internalName.substring(0, dollar);
            if (ALWAYS.contains(outer) || QUIET.contains(outer) || isLogging(outer) || Program.replaced(internalName) || parallelHelper(outer)) {
                return true;
            }
            return listed(internalName.replace('/', '.'));
        }

        private static final Set<String> PURE_CLASSES = Set.of(
                "java/lang/Object", "java/lang/String", "java/lang/StringBuilder", "java/lang/AbstractStringBuilder",
                "java/lang/CharSequence", "java/lang/Integer", "java/lang/Long", "java/lang/Short", "java/lang/Byte",
                "java/lang/Character", "java/lang/Boolean", "java/lang/Double", "java/lang/Float", "java/lang/Number",
                "java/lang/Math", "java/lang/StrictMath", "java/lang/Enum", "java/lang/Record", "java/lang/Class",
                "java/lang/Comparable", "java/lang/Iterable", "java/lang/Runnable", "java/lang/Throwable",
                "java/lang/Exception", "java/lang/RuntimeException", "java/lang/Error", "java/lang/Void",
                "java/util/Objects", "java/util/ArrayList", "java/util/LinkedList", "java/util/HashMap",
                "java/util/HashSet", "java/util/LinkedHashMap", "java/util/LinkedHashSet", "java/util/TreeMap",
                "java/util/TreeSet", "java/util/ArrayDeque", "java/util/PriorityQueue", "java/util/EnumMap",
                "java/util/EnumSet", "java/util/RegularEnumSet", "java/util/JumboEnumSet", "java/util/IdentityHashMap",
                "java/util/BitSet", "java/util/Optional", "java/util/OptionalInt", "java/util/OptionalLong",
                "java/util/OptionalDouble", "java/util/StringJoiner", "java/util/Arrays", "java/util/Collections",
                "java/util/List", "java/util/Map", "java/util/Set", "java/util/Collection", "java/util/Iterator",
                "java/util/ListIterator", "java/util/Comparator", "java/util/Deque", "java/util/Queue",
                "java/util/NavigableMap", "java/util/NavigableSet", "java/util/SortedMap", "java/util/SortedSet",
                "java/util/AbstractList", "java/util/AbstractMap", "java/util/AbstractSet", "java/util/AbstractCollection",
                "java/util/AbstractQueue", "java/util/AbstractSequentialList", "java/util/ImmutableCollections",
                "java/util/Spliterator", "java/util/Spliterators", "jdk/internal/util/ArraysSupport",
                "java/lang/ThreadLocal", "java/lang/InheritableThreadLocal",
                // Reviewed since (4404b0a), with the CharacterData* tables below.
                "java/util/TimSort", "java/util/ComparableTimSort", "java/util/Dictionary");
        private static final List<String> PURE_PACKAGES = List.of("java/util/function/", "java/util/stream/", "java/util/regex/", "java/math/", "java/time/");
        private static final List<String> SYNC_EXCEPTIONS = List.of("java/util/Collections$Synchronized");
        private static final List<String> SYNC_PREFIXES = List.of(
                "java/util/concurrent/", "java/lang/invoke/", "java/lang/ref/", "java/io/", "java/lang/Thread",
                "java/lang/System", "java/lang/Runtime", "java/lang/StringBuffer", "java/util/Vector",
                "java/util/Hashtable", "java/util/Properties", "java/util/Random", "java/util/Stack",
                "java/util/Collections$Synchronized", "jdk/internal/misc/Unsafe", "sun/misc/Unsafe");

        enum Kind {
            PURE,
            SYNC,
            UNKNOWN
        }

        static Kind classify(String internalName) {
            if (internalName.startsWith("[")) {
                return Kind.PURE;
            }
            for (String p : SYNC_EXCEPTIONS) {
                if (internalName.startsWith(p)) {
                    return Kind.SYNC;
                }
            }
            int dollar = internalName.indexOf('$');
            String outer = dollar < 0 ? internalName : internalName.substring(0, dollar);
            if (PURE_CLASSES.contains(outer) || outer.startsWith("java/lang/CharacterData")) {
                return Kind.PURE;
            }
            for (String p : PURE_PACKAGES) {
                if (internalName.startsWith(p)) {
                    return Kind.PURE;
                }
            }
            for (String p : SYNC_PREFIXES) {
                if (internalName.startsWith(p)) {
                    return Kind.SYNC;
                }
            }
            return Kind.UNKNOWN;
        }

        static LoopRules.Treat treat(List<String> spins, List<String> working, List<String> aggressive, boolean heuristic, String className,
                                     String method, int line, int nth) {
            int spin = closest(spins, className, method, line, nth), work = closest(working, className, method, line, nth);
            if (spin < 0 && work < 0) {
                if (closest(aggressive, className, method, line, nth) >= 0) {
                    return LoopRules.Treat.AGGRESSIVE;
                }
                return heuristic ? LoopRules.Treat.FOUND : LoopRules.Treat.WORK;
            }
            return work >= spin ? LoopRules.Treat.WORK : LoopRules.Treat.SPIN;
        }

        private static int closest(List<String> rules, String className, String method, int line, int nth) {
            int best = -1;
            for (String rule : rules) {
                int hash = rule.indexOf('#');
                if (hash < 0) {
                    String pkg = rule.substring(0, rule.length() - 1);
                    if (className.startsWith(pkg) && className.indexOf('.', pkg.length()) < 0) {
                        best = Math.max(best, 0);
                    }
                    continue;
                }
                if (!rule.regionMatches(0, className, 0, hash) || className.length() != hash) {
                    continue;
                }
                String m = rule.substring(hash + 1);
                if (m.equals("*")) {
                    best = Math.max(best, 1);
                    continue;
                }
                int colon = m.indexOf(':'), bracket = m.indexOf('[');
                if (colon >= 0) {
                    if (m.substring(0, colon).equals(method) && Integer.parseInt(m.substring(colon + 1)) == line) {
                        best = Math.max(best, 3);
                    }
                } else if (bracket >= 0) {
                    if (m.substring(0, bracket).equals(method) && Integer.parseInt(m.substring(bracket + 1, m.length() - 1)) == nth) {
                        best = Math.max(best, 3);
                    }
                } else if (m.equals(method)) {
                    best = Math.max(best, 2);
                }
            }
            return best;
        }
    }
}
