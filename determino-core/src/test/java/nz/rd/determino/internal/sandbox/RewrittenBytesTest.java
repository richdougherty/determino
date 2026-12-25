package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import nz.rd.determino.Option;
import nz.rd.determino.RulesForTests;
import org.junit.jupiter.api.Test;

/**
 * The rewriter's output, pinned: a broad, fixed set of classes (every class of the test examples, and JDK classes
 * rewritten as surrogates with {@code nz.rd.determino.internal.edition.E2026_12.CONCURRENCY} UNDER_TEST) is rewritten under several {@link Rewriting}s, and a SHA-256
 * over the rewritten bytes and the site table each rewrite fills must match the value recorded here. It is the gate
 * for changes to {@link SiteRewriter} that must not change what it writes (moving code between classes): any
 * difference, however small, changes the digest. A change that is meant to change the output records the new values.
 *
 * <p>The digests are computed in the test's own JVM, after whatever ran in it before: the rewriter's output doesn't
 * depend on identity hashes or on anything else that differs from one JVM to the next, which
 * {@link #rewritingGivesTheSameBytesAndSitesWhateverTheIdentityHashes} checks class by class.
 *
 * <p>Each class is rewritten in a fresh {@link Program}, so its site numbers don't depend on the classes before it,
 * and the classes of each configuration are also rewritten together, in order, in one program, so that what the
 * rewriter keeps from one class to the next is covered too.
 *
 * <p>The digests also depend on the examples compiled into the test classes and on the JDK's own class files: adding
 * an example, or running on another JDK release, changes them. Record them again then, from the code before the
 * change under test, on each JDK ({@link #byJdk}), and from a clean build ({@code mvn clean} first): an
 * incremental one keeps class files an earlier javac wrote, and the digests cover those.
 */
class RewrittenBytesTest {
    /** JDK classes rewritten as surrogates: the concurrency classes inside, the hash collections not stepped inside, logging's. */
    static final List<String> JDK = List.of(
            "java.util.concurrent.ConcurrentHashMap",
            "java.util.concurrent.ConcurrentSkipListMap",
            "java.util.concurrent.ConcurrentLinkedQueue",
            "java.util.concurrent.CopyOnWriteArrayList",
            "java.util.concurrent.LinkedBlockingQueue",
            "java.util.concurrent.ArrayBlockingQueue",
            "java.util.concurrent.SynchronousQueue",
            "java.util.concurrent.CompletableFuture",
            "java.util.concurrent.FutureTask",
            "java.util.concurrent.ForkJoinPool",
            "java.util.concurrent.ForkJoinTask",
            "java.util.concurrent.ThreadPoolExecutor",
            "java.util.concurrent.ScheduledThreadPoolExecutor",
            "java.util.concurrent.Executors",
            "java.util.concurrent.CountDownLatch",
            "java.util.concurrent.Semaphore",
            "java.util.concurrent.CyclicBarrier",
            "java.util.concurrent.Phaser",
            "java.util.concurrent.ThreadLocalRandom",
            "java.util.concurrent.locks.ReentrantLock",
            "java.util.concurrent.locks.ReentrantReadWriteLock",
            "java.util.concurrent.locks.AbstractQueuedSynchronizer",
            "java.util.concurrent.locks.AbstractQueuedSynchronizer$ConditionObject",
            "java.util.concurrent.locks.StampedLock",
            "java.util.concurrent.locks.LockSupport",
            "java.util.concurrent.atomic.AtomicInteger",
            "java.util.concurrent.atomic.AtomicLong",
            "java.util.concurrent.atomic.AtomicReference",
            "java.util.concurrent.atomic.LongAdder",
            "java.util.concurrent.atomic.Striped64",
            "java.util.concurrent.atomic.AtomicIntegerFieldUpdater$AtomicIntegerFieldUpdaterImpl",
            "java.util.HashMap",
            "java.util.HashSet",
            "java.util.Hashtable",
            "java.util.stream.ReferencePipeline",
            "java.util.logging.Logger",
            "java.util.logging.LogRecord",
            "java.util.logging.LogManager");

    /**
     * What each configuration rewrites, by name, and the digest recorded for it; {@code more}, classes it rewrites
     * after the listed examples (by binary name).
     */
    private record Case(String name, Rewriting rewriting, boolean jdk, String expected, List<String> more) {
        Case(String name, Rewriting rewriting, boolean jdk, String expected) {
            this(name, rewriting, jdk, expected, List.of());
        }
    }

    /** The program subset's example, its service and worker THREAD_SAFE and its cache NOT_THREAD_SAFE. */
    private static final List<String> SUBSET = List.of(
            "examples.subset.Requests",
            "examples.subset.Service",
            "examples.subset.Worker",
            "examples.subset.cache.Cache");

    /** The cases' rewritings, as a scenario's rules make them ({@code Rules.rewriteKey}). */
    static final Rewriting INSIDE = RulesForTests.none().treat(nz.rd.determino.Treatment.UNDER_TEST, nz.rd.determino.internal.edition.E2026_12.CONCURRENCY).rewriteKey();

    /**
     * The digest recorded on the running JDK, with the test classes compiled by that JDK's javac (as each CI job
     * does): the JDK's own class files (the surrogates), what the rewriter finds in them, and javac's output for the
     * examples differ between releases. After running on one JDK, rebuild before running on the other.
     */
    private static String byJdk(String jdk21, String jdk25) {
        return Runtime.version().feature() >= 25 ? jdk25 : jdk21;
    }

    private static final List<Case> CASES = List.of(
            // Recorded from clean builds. They change when the rewriter's output does, and when the examples do: record them
            // again only once you know which it was.
            new Case("default", Rewriting.NONE, false, byJdk("1e62dcccc35d265ed0de5373b5ee5ac4abe5ecb9d26e556a5f28f6d293f0d0d2", "6b04cc57723316ed5372a15908852d5cd7d54f0861610cd9990d704ae3c75766")),
            new Case("jdkConcurrency", INSIDE, true, byJdk("2e1e14ea584565ed8d4663dd44fd68afae403efdcd6c44b04388b6b922e62d7c", "ab73e66e82031ab0c00953f81417a2fc9dcb7ccf9115f54d6150422d936bc350")),
            new Case("collected, lastUse", INSIDE.withCollected(true, true), true, byJdk("3b0570c79ee8a82333c93a2708d896d8677e4cb2635afe95983a808ad322ae97", "4a7ea1ec51a66fab552c25b21bfc717581d20914e180a896a9bf2fd2b7cf9120")),
            new Case(
                    "entryFaults, a fault point and a probe",
                    INSIDE.withEntryFaults(true)
                            .withFaultPoints(Set.of("examples.LostUpdate#run", "examples.HelloWorld#main"))
                            .withProbes(Set.of("examples.DoubleCheckedLocking#*")),
                    true,
                    byJdk("47431285e210f4c0ec333d3949601b85b4f2d2f970bb7da7c639c99c83cf6856", "4ff86918b495f5304a75cc9e277b91ccb8e3f1f089b82a97100eeae9513f2e5a")),
            new Case(
                    "scoped settings",
                    RulesForTests.none()
                            .treat(nz.rd.determino.Treatment.UNDER_TEST, nz.rd.determino.internal.edition.E2026_12.CONCURRENCY)
                            .with(Option.MEMORY_MODEL, "examples.dcl.*", nz.rd.determino.MemoryModel.SEQUENTIAL)
                            .with(Option.UNSTEPPED_ARRAYS, "examples.arrays.*", true)
                            .with(Option.PENDING_LOADS, true)
                            .with(Option.PENDING_LOADS, "java.util.concurrent.locks.*", false)
                            .rewriteKey(),
                    true,
                    byJdk("4684c236f681cea4b7dd93ad2c98432b86dc2356bb15c4f6247016775b4bc37b", "b029f9be2a7fbe1aa8bb236e8b6cfbaed412a0281c72a504c92249024ae0ec90")),
            new Case(
                    "concurrentUse EXPLORED", // As recorded under -Ddetermino.checkConfinedUse=false, which it replaces.
                    RulesForTests.none()
                            .treat(nz.rd.determino.Treatment.UNDER_TEST, nz.rd.determino.internal.edition.E2026_12.CONCURRENCY)
                            .with(Option.CONCURRENT_USE, "**", nz.rd.determino.Treatment.ConcurrentUse.EXPLORED)
                            .rewriteKey(),
                    true,
                    byJdk("2af5f49b58dc254e77f06d3474302c987b7d07d42c60c0c4e468912a15734dcd", "24acbbba9d08394ec913b5a2e2fa2f7e575b716437de1e294a5f9d61b844d7ba")),
            new Case(
                    "program subset AT_CALLS",
                    RulesForTests.none()
                            .treat(nz.rd.determino.Treatment.THREAD_SAFE, "examples.subset.Service")
                            .treat(nz.rd.determino.Treatment.THREAD_SAFE, "examples.subset.Worker")
                            .treat(nz.rd.determino.Treatment.NOT_THREAD_SAFE, "examples.subset.cache.**")
                            .rewriteKey(),
                    false,
                    byJdk("224571d2eb35aa3b0898a5985928e9692d31079198d23a94815059fd3b1b4029", "be08ef4f0484a41e8d995b90b67871d666804342fd951e5844ce8ec01002b6aa"),
                    SUBSET));

    /** The first line of a recorded file: the JDK it was recorded on, to the update. */
    private static final String UPDATE = "# JDK ";

    /**
     * Each class's digest under each case, recorded for the running JDK's release ({@code rewritten-bytes/jdk21.txt}, {@code jdk25.txt}):
     * a change names the classes it changed, where the combined digests ({@link #CASES}) only say that something did.
     * Where the file is there it is the check, as it is on JDK 21 and 25; the combined digests are the check on a JDK
     * with no file.
     * {@code -Ddetermino.record=true} writes it, from a clean build.
     */
    private static String perClassFile() {
        return "rewritten-bytes/jdk" + Runtime.version().feature() + ".txt";
    }

    @Test
    void theRewriterWritesWhatItWroteBefore() throws Exception {
        Map<String, String> perClass = new java.util.TreeMap<>();
        digestsHere().forEach((k, v) -> {
            if (k.contains(" | ")) {
                perClass.put(k, v);
            }
        });
        String recorded;
        try (InputStream in = RewrittenBytesTest.class.getClassLoader().getResourceAsStream(perClassFile())) {
            recorded = in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        StringBuilder text = new StringBuilder();
        perClass.forEach((k, v) -> text.append(k).append('=').append(v).append('\n'));
        if (Boolean.getBoolean("determino.record")) {
            Path file = Path.of("src/test/resources").resolve(perClassFile());
            Files.createDirectories(file.getParent());
            Files.writeString(file, UPDATE + Runtime.version() + "\n" + text);
            return;
        }
        if (recorded != null) {
            Map<String, String> want = new java.util.TreeMap<>();
            String recordedOn = null;
            for (String line : recorded.split("\n")) {
                if (line.startsWith(UPDATE)) {
                    recordedOn = line.substring(UPDATE.length());
                    continue;
                }
                int eq = line.lastIndexOf('=');
                if (eq > 0) {
                    want.put(line.substring(0, eq), line.substring(eq + 1));
                }
            }
            List<String> differ = new ArrayList<>();
            for (String k : perClass.keySet()) {
                if (!perClass.get(k).equals(want.get(k))) {
                    differ.add(want.containsKey(k) ? k : k + " (new)");
                }
            }
            for (String k : want.keySet()) {
                if (!perClass.containsKey(k)) {
                    differ.add(k + " (gone)");
                }
            }
            // Another update's class files may differ, as 25.0.2's ForkJoinTask does from 25.0.5's: then this can't say
            // whether the rewriter's output changed.
            assumeTrue(
                    differ.isEmpty()
                            || recordedOn == null
                            || recordedOn.equals(Runtime.version().toString()),
                    "Not compared: " + perClassFile() + " was recorded on " + recordedOn + ", and this is "
                            + Runtime.version() + ", where " + differ.size() + " classes differ: " + differ);
            assertEquals(
                    List.of(),
                    differ.size() > 40 ? differ.subList(0, 40) : differ,
                    differ.size() + " rewritten classes differ from " + perClassFile()
                            + " (record again with -Ddetermino.record=true, from a clean build, if meant)");
            return;
        }
        Map<String, String> got = digests(false);
        List<String> failures = new ArrayList<>();
        for (Case c : CASES) {
            if (!c.expected().equals(got.get(c.name()))) {
                failures.add(c.name() + ": " + got.get(c.name()));
            }
        }
        assertEquals(List.of(), failures, "rewritten bytes differ");
    }

    /**
     * The same classes, rewritten with the same settings in two JVMs whose identity hashes differ (this one, and one
     * with every hash the same), give the same bytes and the same site table, class by class.
     * Before the rewriter ordered what it took from identity maps and sets (parameters' site numbers, sources'
     * arrays) by the code, the {@code ForkJoinPool} and {@code ConcurrentHashMap} surrogates and
     * {@code examples.dcl.FinalFields} and {@code LazyInit}, among others, differed here. This JVM's digests are
     * {@link #theRewriterWritesWhatItWroteBefore}'s, made once ({@link #digestsHere}): a second JVM with the default
     * hashes, as there was, rewrote every class again for nothing.
     */
    @Test
    void rewritingGivesTheSameBytesAndSitesWhateverTheIdentityHashes() throws Exception {
        Process p = child("-XX:+UnlockExperimentalVMOptions", "-XX:hashCode=2");
        Map<String, String> here = digestsHere();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), output);
        Map<String, String> there = new LinkedHashMap<>();
        for (String line : output.split("\n")) {
            if (line.startsWith(DIGEST)) {
                int eq = line.lastIndexOf('=');
                there.put(line.substring(DIGEST.length(), eq), line.substring(eq + 1).trim());
            }
        }
        assertTrue(there.size() > CASES.size(), output);
        List<String> differ = new ArrayList<>();
        here.forEach((k, v) -> {
            if (!v.equals(there.get(k))) {
                differ.add(k);
            }
        });
        assertEquals(here.keySet(), there.keySet());
        assertEquals(List.of(), differ, "rewritten differently in the two JVMs");
    }

    /** {@link #digests digests(true)} in this JVM, made by whichever test asks first. */
    private static Map<String, String> here;

    private static synchronized Map<String, String> digestsHere() throws Exception {
        if (here == null) {
            here = digests(true);
        }
        return here;
    }

    /** A JVM running {@link #main}, with {@code options}. */
    private static Process child(String... options) throws IOException {
        List<String> command = new ArrayList<>();
        command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of(options));
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), RewrittenBytesTest.class.getName()));
        return new ProcessBuilder(command).redirectErrorStream(true).start();
    }

    /** Prints each case's digest and each class's, as {@value #DIGEST}key=digest ({@link #digests}). */
    public static void main(String[] args) throws Exception {
        digests(true).forEach((k, v) -> System.out.println(DIGEST + k + "=" + v));
    }

    /**
     * Each case's digest, by its name; and with {@code perClass}, each class's (rewritten alone, with its site table)
     * by {@code case | class}, and the classes' rewritten together by {@code case | together}.
     */
    private static Map<String, String> digests(boolean perClass) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> examples = examples();
        for (Case c : CASES) {
            List<String> classes = new ArrayList<>(examples);
            classes.addAll(c.more());
            if (c.jdk()) {
                JDK.forEach(n -> classes.add(Program.SURROGATE.replace('/', '.') + n));
            }
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            for (String name : classes) {
                Program alone = new Program(RewrittenBytesTest.class.getClassLoader(), c.rewriting());
                MessageDigest one = MessageDigest.getInstance("SHA-256");
                add(d, one, alone, name);
                add(d, one, alone.sites);
                if (perClass) {
                    out.put(c.name() + " | " + name, HexFormat.of().formatHex(one.digest()));
                }
            }
            Program together = new Program(RewrittenBytesTest.class.getClassLoader(), c.rewriting());
            MessageDigest all = MessageDigest.getInstance("SHA-256");
            for (String name : classes) {
                add(d, all, together, name);
            }
            add(d, all, together.sites);
            if (perClass) {
                out.put(c.name() + " | together", HexFormat.of().formatHex(all.digest()));
            }
            out.put(c.name(), HexFormat.of().formatHex(d.digest()));
        }
        return out;
    }

    private static final String DIGEST = "digest: ";

    /**
     * The classes under {@code examples/} in the test classes whose source file {@code rewritten-bytes-examples.txt}
     * lists (with their nested classes), by binary name, sorted. The list is fixed, so that a new example doesn't
     * change the digests: add to it only when recording them again.
     */
    static List<String> examples() throws IOException, URISyntaxException {
        ClassLoader loader = RewrittenBytesTest.class.getClassLoader();
        Set<String> listed;
        try (InputStream in = loader.getResourceAsStream("rewritten-bytes-examples.txt")) {
            listed = Set.copyOf(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList());
        }
        Path dir = Paths.get(loader.getResource("examples").toURI());
        Path base = dir.getParent();
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(p -> p.toString().endsWith(".class"))
                    .map(p -> base.relativize(p).toString().replace('\\', '/'))
                    .map(p -> p.substring(0, p.length() - ".class".length()).replace('/', '.'))
                    .filter(n -> listed.contains(n.contains("$") ? n.substring(0, n.indexOf('$')) : n))
                    .sorted()
                    .toList();
        }
    }

    /** A class's rewritten bytes, into both digests. */
    static void add(MessageDigest d, MessageDigest also, Program p, String name) {
        text(d, also, name);
        byte[] bytes;
        try {
            bytes = p.guestClass(name);
        } catch (RuntimeException | LinkageError e) {
            text(d, also, "failed: " + e);
            return;
        }
        if (bytes == null) {
            text(d, also, "none");
            return;
        }
        d.update(bytes);
        also.update(bytes);
    }

    /** A site table, into both digests. */
    static void add(MessageDigest d, MessageDigest also, Sites sites) {
        for (int id = 0; id < sites.size(); id++) {
            text(d, also, sites.get(id).toString());
            int[] sources = sites.sources(id);
            text(d, also, sources == null ? "-" : Arrays.toString(sources));
            Sites.HandOver h = sites.handOver(id);
            text(d, also, h == null ? "-" : h.callee() + Arrays.deepToString(h.arguments()));
            Sites.Parameter param = sites.parameter(id);
            text(d, also, String.valueOf(param));
            text(d, also, String.valueOf(sites.isContained(id)));
        }
    }

    private static void text(MessageDigest d, MessageDigest also, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        for (MessageDigest m : new MessageDigest[] {d, also}) {
            m.update(bytes);
            m.update((byte) 0);
        }
    }
}
