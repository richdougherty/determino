package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Search;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What runs do, pinned: every example program ({@link SameStepsTest#examples}) runs once as usual, once at random and in small
 * searches, under each memory model and two editions ({@link #COLUMNS}), and a digest of the steps, results, outcomes and
 * schedules must match the one recorded. It is the gate for changes to the engine, the search and the memory models
 * that must not change what they do, as {@code RewrittenBytesTest} is for the rewriter's, which sees none of those.
 *
 * <p>A change that is meant to change runs records them again: {@code -Ddetermino.record=true}, from a clean build
 * (the digests cover where in the code each step is). The JDK's own code is part of many runs, so each JDK has a file, and
 * a JDK with none is not checked. {@link #ABOUT_THE_BUILD} are left out. {@code -Ddetermino.runs=examples.spin} (a prefix)
 * checks only the examples it names, and writes what is behind their digests to {@code target/recorded-runs.txt}, to compare
 * two builds; with {@code determino.record}, records those alone.
 *
 * <p>The examples are split over this class and three that extend it, which the build runs side by side, as it does any
 * classes: {@code -Dtest='RecordedRuns*Test'} is all of it. This one alone does the examples that {@code determino.runs} names.
 */
@Tag("slow")
class RecordedRunsTest {
    /** Low, so that a loop that waits for good is no longer than any other run. */
    private static final long STEPS = 2_000;

    private static final int RUNS = 40;

    private static final String CLASSES =
            RecordedRunsTest.class.getProtectionDomain().getCodeSource().getLocation().getPath();

    private static final int PARTS = 4;

    /**
     * Examples that list what is on their class path, so how they run goes by how the build was made: the examples' own
     * directory, which any new one is in; and the jars' manifests, one more after {@code mvn install} than {@code mvn test}.
     */
    private static final Set<String> ABOUT_THE_BUILD = Set.of(
            "examples.OwnResources.files", "examples.Resources.classPath", "examples.Resources.everyManifest");

    /** Which of the {@link #PARTS} this class does. */
    int part() {
        return 0;
    }

    /** Whether this part has the example. */
    private boolean mine(String name) {
        return !ABOUT_THE_BUILD.contains(name)
                && (System.getProperty("determino.runs") != null || Math.floorMod(name.hashCode(), PARTS) == part());
    }

    private record Column(MemoryModel model, Edition edition) {
        @Override
        public String toString() {
            return model + (edition == Edition.E2026_12_MAXIMAL ? "+max" : "");
        }
    }

    /** The typical edition under every model; and the maximal one, for the compiler's anomalies, on each kind of model. */
    private static final List<Column> COLUMNS = Stream.concat(
                    Stream.of(MemoryModel.values()).map(m -> new Column(m, Edition.E2026_12_TYPICAL)),
                    Stream.of(MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM)
                            .map(m -> new Column(m, Edition.E2026_12_MAXIMAL)))
            .toList();

    private static String file() {
        return "recorded-runs/jdk" + Runtime.version().feature() + ".txt";
    }

    @Test
    void theExamplesRunAsTheyDidBefore() throws Exception {
        String only = System.getProperty("determino.runs");
        boolean record = Boolean.getBoolean("determino.record");
        assumeTrue(only == null || part() == 0, "RecordedRunsTest does the examples named");
        String recorded;
        try (InputStream in = RecordedRunsTest.class.getClassLoader().getResourceAsStream(file())) {
            recorded = in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assumeTrue(recorded != null || record, "no " + file());
        Map<String, List<String>> here = runs(only);
        assertTrue(here.size() > (only == null ? 900 / PARTS : 0), here.size() + " examples");
        if (record) {
            record(here, only);
            return;
        }
        Map<String, List<String>> before = new TreeMap<>();
        for (String line : recorded.split("\n")) {
            String[] parts = line.split(" = ");
            if (mine(parts[0]) && (only == null || parts[0].startsWith(only))) {
                before.put(parts[0], List.of(parts[1].split(" ")));
            }
        }
        List<String> differ = new ArrayList<>();
        here.forEach((name, cells) -> {
            List<String> was = before.remove(name);
            if (was == null) {
                differ.add(name + " (new)");
                return;
            }
            for (int i = 0; i < cells.size(); i++) {
                if (!cells.get(i).equals(was.get(i))) {
                    differ.add(name + " under " + COLUMNS.get(i) + ": " + was.get(i) + " is now " + cells.get(i));
                }
            }
        });
        before.keySet().forEach(name -> differ.add(name + " (gone)"));
        assertEquals(
                List.of(),
                differ.size() > 40 ? differ.subList(0, 40) : differ,
                differ.size() + " runs differ from " + file()
                        + " (record again with -Ddetermino.record=true, from a clean build, if meant)");
    }

    /** Puts this part's lines in the file in place of those it had: the other parts, in JVMs of their own, do so too. */
    private void record(Map<String, List<String>> here, String only) throws IOException {
        Path to = Path.of("src/test/resources").resolve(file());
        Files.createDirectories(to.getParent());
        try (FileChannel all = FileChannel.open(
                        Path.of("target/recorded-runs.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock alone = all.lock()) {
            Map<String, String> lines = new TreeMap<>();
            for (String line : Files.exists(to) ? Files.readAllLines(to) : List.<String>of()) {
                String name = line.substring(0, line.indexOf(" = "));
                if (!mine(name) || only != null && !name.startsWith(only)) {
                    lines.put(name, line);
                }
            }
            here.forEach((name, cells) -> lines.put(name, name + " = " + String.join(" ", cells)));
            Files.writeString(to, String.join("\n", lines.values()) + "\n");
        }
    }

    /** Each example's cells, one a column; those whose class starts with {@code only}, if not null, with what is behind them written out. */
    private Map<String, List<String>> runs(String only) throws Exception {
        // One at a time: the other parts have the other cores. Two for the examples named, with none beside them.
        ExecutorService pool = Executors.newFixedThreadPool(only == null ? 1 : 2);
        try {
            Map<String, Future<List<String>>> made = new TreeMap<>();
            Set<String> behind = only == null ? null : new ConcurrentSkipListSet<>();
            SameStepsTest.examples().forEach((name, method) -> {
                if (mine(name) && (only == null || name.startsWith(only))) {
                    made.put(name, pool.submit(() -> cells(name, method, behind)));
                }
            });
            Map<String, List<String>> all = new TreeMap<>();
            for (Map.Entry<String, Future<List<String>>> e : made.entrySet()) {
                all.put(e.getKey(), e.getValue().get());
            }
            if (behind != null) {
                Files.writeString(Path.of("target/recorded-runs.txt"), String.join("", behind));
            }
            return all;
        } finally {
            pool.shutdownNow();
        }
    }

    private static List<String> cells(String name, Method m, Set<String> print) {
        List<String> cells = new ArrayList<>();
        for (Column c : COLUMNS) {
            List<String> behind = new ArrayList<>();
            cells.add(cell(m, c, behind));
            if (print != null) {
                print.add(name + " under " + c + " = " + cells.getLast() + "\n  " + String.join("\n  ", behind) + "\n");
            }
        }
        return cells;
    }

    private static SearchResult search(Search search, List<String> behind) {
        SearchResult r = search.maxRuns(RUNS).run();
        behind.add(r.runs() + " runs, " + r.pruned() + " pruned, " + r.complete() + ", " + r.spinsSkipped());
        r.outcomes().forEach((label, o) -> behind.add(label + " by " + o.schedule() + ", " + o.traceHash() + ", " + r.races().get(label)));
        return r;
    }

    /**
     * The usual run's steps, the runs of the search, and the start of a SHA-256 over {@code behind}, which it fills. A
     * program that leaves the run's control ends as the host's timing has it: for those, only that. Nothing is caught
     * here: a cell that said only that something was thrown would match whatever broke.
     */
    private static String cell(Method m, Column c, List<String> behind) {
        Scenario s = Scenario.of(m.getDeclaringClass(), m.getName())
                .edition(c.edition())
                .memoryModel(c.model())
                .stepLimit(STEPS)
                .strictStalls();
        try {
            Outcome usual = s.run(Oracle.usual());
            if (usual.kind() == Outcome.Kind.LOST_CONTROL) {
                return "lost";
            }
            for (Outcome o : List.of(usual, s.run(Oracle.random(7, 0.2)))) {
                behind.add(o.traceHash() + " " + o.steps() + " " + o.choices() + " " + o.virtualNanos() + " " + o.label());
            }
            SearchResult r = search(s.search().bound(1), behind);
            if (c.equals(COLUMNS.get(0))) {
                // What a search leaves out shows from the second departure on. It is the same whatever the model.
                search(s.search().bound(2), behind);
                search(s.search().bound(2).reduction(Reduction.NONE), behind);
                search(s.search().reduction(Reduction.SLEEP_SETS), behind); // Without a bound, as they must be.
            }
            if (behind.stream().anyMatch(b -> b.contains("LOST_CONTROL("))) {
                return "lost";
            }
            // A run made here never follows a schedule of another's: a digest must not take in one that says it did.
            for (String b : behind) {
                if (b.contains("DIVERGED(")) {
                    throw new AssertionError(m + " under " + c + " diverged: " + b);
                }
            }
            // Some examples say where their classes are, which is another place in each checkout.
            behind.replaceAll(b -> b.replace(CLASSES, "/classes/"));
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.join("\n", behind).getBytes(StandardCharsets.UTF_8));
            return usual.steps() + "/" + r.runs() + "/" + HexFormat.of().formatHex(digest, 0, 5);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
