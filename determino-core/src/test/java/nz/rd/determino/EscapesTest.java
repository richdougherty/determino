package nz.rd.determino;

import nz.rd.determino.internal.engine.SystemProperties;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The escape detector ({@code -Ddetermino.internal.escapes=<file>}, {@code internal.host.Escapes}): which of the host's JDK
 * classes a run's thread enters from the program's code, over a spread of examples, against a baseline
 * ({@code escapes-baseline.txt}: the {@code reviewed} and {@code unreviewed} ones; the kernel isn't compared). A class
 * that isn't in the baseline fails the test: the program reached more of the host's JDK than before. One that has
 * gone is only reported: the baseline can be tightened. To write the baseline again, from this checkout:
 * {@code mvn -o test -pl determino-core -Dtest=EscapesTest -Ddetermino.internal.escapes.record=true}.
 *
 * <p>The baseline covers every supported JDK: JDK 25 reaches classes JDK 21 doesn't have or doesn't reach (the
 * class-file API, {@code StableValue}, ...), and the other way round. Record it on JDK 21, then on JDK 25 with
 * {@code -Ddetermino.internal.escapes.record=union}, which keeps every class already in the baseline and adds what
 * this JDK reaches.
 *
 * <p>The examples run in other JVMs, one of them with every identity hash 1, since the detector instruments the whole
 * JDK of the JVM it is in. They also show that the detector changes no run: each run there is the same as here.
 */
@Tag("slow") // A minute and a half (two child JVMs with the whole JDK instrumented): left out of -Pquick.
public class EscapesTest {
    private static final Map<String, Supplier<Scenario>> SCENARIOS = new LinkedHashMap<>();

    static {
        SCENARIOS.put("threads", () -> Scenario.main(examples.HelloWorldThreads.class));
        // java.util.concurrent left outside: its maps and atomics, from two threads.
        SCENARIOS.put("maps and atomics", () -> Scenario.of(examples.juc.MapCounting.class, "scenario", "PUT_IF_ABSENT_COUNTER"));
        SCENARIOS.put("executor inside", () -> Scenario.of(examples.juc.InterruptHunt.class, "scenario", "ThreadPoolExecutor")
                .treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY));
        SCENARIOS.put("logging", () -> Scenario.of(examples.env.HostStatics.class, "logging"));
        SCENARIOS.put("files", () -> Scenario.main(examples.files.NioFiles.class));
        SCENARIOS.put("network", () -> Scenario.of(examples.net.Retries.class, "scenario", "NAIVE")
                .networkLatency(Duration.ZERO, Duration.ofMillis(30)));
        SCENARIOS.put("time", () -> Scenario.of(examples.Times.class, "now"));
        SCENARIOS.put("text", () -> Scenario.of(examples.jdk.RacyText.class, "everyday"));
        SCENARIOS.put("streams inside", () -> Scenario.of(examples.jdk.ParallelWork.class, "parallelStream")
                .treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY).processors(4));
    }

    private static final String RUN = "run: ";
    private static final String BASELINE = "escapes-baseline.txt";

    /** Each scenario under two seeds: what it printed, how many steps it took and their trace. */
    private static List<String> runs() {
        List<String> out = new ArrayList<>();
        SCENARIOS.forEach((name, scenario) -> {
            for (long seed = 0; seed < 2; seed++) {
                Outcome o = scenario.get().run(Oracle.random(seed, 0.3));
                out.add(name + " seed " + seed + ": " + o.steps() + " steps, trace " + Long.toHexString(o.traceHash()) + ", "
                        + ascii(o.label()));
            }
        });
        return out;
    }

    /** As the child prints it, whatever its stdout's encoding. */
    private static String ascii(String s) {
        StringBuilder sb = new StringBuilder();
        s.chars().forEach(c -> sb.append(c >= ' ' && c < 127 ? String.valueOf((char) c) : String.format("\\u%04x", c)));
        return sb.toString();
    }

    public static void main(String[] args) {
        runs().forEach(r -> System.out.println(RUN + r));
    }

    @Test
    void theProgramReachesNoMoreOfTheHostsJdkThanTheBaselineSays() throws Exception {
        List<String> here = runs();
        // One JVM at a time: a run's first classes are made while the engine waits for its first step, which on a
        // loaded machine, with the whole JDK instrumented, can take long enough to look like a hang.
        Map<String, String> found = escapesIn(here, "the same runs with the detector on");
        // Every identity hash 1: the host's hash maps reached from the program's code turn bins into trees.
        Map<String, String> foundHashed = escapesIn(here, "the same runs with the detector on, every identity hash 1",
                "-XX:+UnlockExperimentalVMOptions", "-XX:hashCode=2");
        String recording = System.getProperty("determino.internal.escapes.record", "false");
        if (recording.equals("true") || recording.equals("union")) {
            record(found, foundHashed, recording.equals("union"));
            return;
        }
        Map<String, String> baseline = baseline();
        List<String> extra = new ArrayList<>(extra(found, baseline));
        extra(foundHashed, baseline).stream().filter(e -> !extra.contains(e)).forEach(extra::add);
        if (!extra.isEmpty()) {
            fail("Not in " + BASELINE + ": the program reached host JDK classes that it didn't before:\n  "
                    + String.join("\n  ", extra)
                    + "\nBring them inside, review them, or write the baseline again with"
                    + " -Ddetermino.internal.escapes.record=true (see EscapesTest).");
        }
        List<String> gone = new ArrayList<>();
        baseline.forEach((c, k) -> {
            if (!k.equals(found.get(c)) && !k.equals(foundHashed.get(c)) && !otherSystems(c) && !UNDER_CONTENTION.contains(c)) {
                gone.add(c + "\t" + k);
            }
        });
        if (!gone.isEmpty()) {
            System.out.println("EscapesTest: " + gone.size() + " classes in " + BASELINE + " weren't reached; the"
                    + " baseline can be tightened (-Ddetermino.internal.escapes.record=true):\n  " + String.join("\n  ", gone));
        }
    }

    /** The scenarios in another JVM with the detector on: its report, once its runs are checked against {@code here}. */
    private static Map<String, String> escapesIn(List<String> here, String message, String... options) throws Exception {
        Path file = Files.createTempFile("determino-escapes", ".txt");
        try {
            List<String> command = new ArrayList<>();
            command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
            command.addAll(List.of(options));
            System.getProperties().forEach((k, v) -> { // What this build chose for every run: the edition, say.
                if (k.toString().startsWith("determino.") && !k.toString().startsWith(SystemProperties.INTERNAL_ESCAPES)) {
                    command.add("-D" + k + "=" + v);
                }
            });
            command.add("-D" + SystemProperties.INTERNAL_ESCAPES + "=" + file);
            command.addAll(List.of("-cp", System.getProperty("java.class.path"), EscapesTest.class.getName()));
            Process child = new ProcessBuilder(command).redirectErrorStream(true).start();
            String all = new String(child.getInputStream().readAllBytes());
            assertEquals(0, child.waitFor(), all);
            List<String> there = all.lines().filter(l -> l.startsWith(RUN)).map(l -> l.substring(RUN.length())).toList();
            List<String> differ = new ArrayList<>();
            for (int i = 0; i < Math.max(here.size(), there.size()); i++) {
                String a = i < here.size() ? here.get(i) : "(none)";
                String b = i < there.size() ? there.get(i) : "(none)";
                if (!a.equals(b)) {
                    differ.add("without: " + a + "\n  with:    " + b);
                }
            }
            assertTrue(differ.isEmpty(), message + ":\n  " + String.join("\n  ", differ));
            Map<String, String> found = parse(Files.readAllLines(file));
            assertTrue(found.containsValue("kernel"), "the detector saw nothing: " + all);
            return found;
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /** Found, but not in the baseline as that kind: an unreviewed class only as unreviewed, a reviewed one as either. */
    private static List<String> extra(Map<String, String> found, Map<String, String> baseline) {
        List<String> out = new ArrayList<>();
        found.forEach((c, k) -> {
            String b = baseline.get(c);
            if (!k.equals("kernel") && (b == null || k.equals("unreviewed") && !b.equals(k))) {
                out.add(c + "\t" + k);
            }
        });
        return out;
    }

    static Map<String, String> baseline() throws IOException {
        try (InputStream in = EscapesTest.class.getResourceAsStream("/" + BASELINE)) {
            return in == null ? Map.of() : parse(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList());
        }
    }

    private static Map<String, String> parse(List<String> lines) {
        Map<String, String> out = new TreeMap<>();
        for (String line : lines) {
            if (!line.startsWith("#") && !line.isBlank()) {
                String[] f = line.split("\t");
                out.put(f[0], f[1]);
            }
        }
        return out;
    }

    /**
     * Classes the program's code reaches only when the host's timing says so, kept in the baseline whether or not a
     * recording run reached them. A host {@code ConcurrentHashMap} (java.util.concurrent is outside in "maps and
     * atomics") that has had contention counts through {@code CounterCell}s, picking one with
     * {@code ThreadLocalRandom.getProbe()}: a CAS that failed because of a host thread, on a loaded machine (seen once,
     * on JDK 25). Which cell counts doesn't change the map's result.
     */
    static final Set<String> UNDER_CONTENTION = Set.of(
            "java.util.concurrent.ThreadLocalRandom", "java.util.concurrent.ConcurrentHashMap$CounterCell");

    /**
     * Whether {@code className} is a class this JDK doesn't have: another system's, which the examples reach there in
     * place of this one's ({@code sun.nio.fs.MacOSXFileSystem} on macOS, where Linux reaches only its superclass).
     */
    static boolean otherSystems(String className) {
        return ClassLoader.getSystemResource(className.replace('.', '/') + ".class") == null;
    }

    /**
     * Both JVMs' reviewed and unreviewed classes, as the new baseline in the checkout's test resources. The baseline's
     * classes of other systems ({@link #otherSystems}) are kept, so that recording on one system doesn't drop
     * another's; with {@code union}, all of the baseline's classes are kept (recording on a second JDK).
     */
    private static void record(Map<String, String> a, Map<String, String> b, boolean union) throws IOException {
        Map<String, String> all = new TreeMap<>(a);
        b.forEach((c, k) -> all.merge(c, k, (x, y) -> x.equals("unreviewed") ? x : y));
        baseline().forEach((c, k) -> {
            if (union || otherSystems(c) || UNDER_CONTENTION.contains(c)) {
                all.merge(c, k, (x, y) -> x.equals("unreviewed") ? x : y);
            }
        });
        all.values().removeIf(k -> k.equals("kernel"));
        Map<String, Integer> counts = new TreeMap<>();
        all.values().forEach(k -> counts.merge(k, 1, Integer::sum));
        List<String> lines = new ArrayList<>();
        lines.add("# EscapesTest's baseline: host JDK classes its examples reach from the program's code, by kind.");
        lines.add("# Written with -Ddetermino.internal.escapes.record=true. " + counts.toString().replaceAll("[{}]", ""));
        all.forEach((c, k) -> lines.add(c + "\t" + k));
        Path file = Paths.get(System.getProperty("determino.root", ".."), "determino-core", "src", "test", "resources", BASELINE);
        Files.write(file, lines, StandardCharsets.UTF_8);
        System.out.println("EscapesTest: wrote " + file + " (" + counts + ")");
    }
}
