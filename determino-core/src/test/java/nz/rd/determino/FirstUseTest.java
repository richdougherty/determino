package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A user's first run, in a JVM of its own, prints nothing but what the program asks for: no JVM warning. Each warning
 * here was seen on first use and removed:
 * <ul>
 *   <li>{@code Sharing is only supported for boot loader classes because bootstrap classpath has been appended}: the
 *       host agent put its bridge on the boot class path; now it defines the bridge in the boot loader
 *       ({@code HostUnsafe.defineInBootLoader}).</li>
 *   <li>JDK 24 and later: {@code A terminally deprecated method in sun.misc.Unsafe has been called}: determino's own
 *       host code used {@code sun.misc.Unsafe}; now {@code jdk.internal.misc.Unsafe}, through the agent
 *       ({@code HostUnsafe}).</li>
 * </ul>
 * The JDK's warning about an agent loaded into a running JVM stays unless the build allows it
 * ({@code -XX:+EnableDynamicAgentLoading}, which the README's setup has) or loads the agent with {@code -javaagent}:
 * {@link #withoutTheFlagTheOnlyWarningIsTheJdksAboutTheAgent} pins that.
 */
class FirstUseTest {
    /** The first run: the README's first search, with its edition chosen (so determino's own note doesn't print). */
    public static final class FirstRun {
        public static void main(String[] args) {
            SearchResult r = Scenario.main(examples.MessagePassing.class)
                    .edition(Edition.E2026_12_TYPICAL)
                    .explore(2, Reduction.NEEDED_DEPARTURES);
            System.out.println(r.outcomes().keySet());
        }
    }

    private static List<String> firstRun(String... jvmOptions) throws IOException, InterruptedException {
        return firstRun(FirstRun.class, jvmOptions);
    }

    private static List<String> firstRun(Class<?> program, String... jvmOptions) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of(jvmOptions));
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), program.getName()));
        ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        // A machine's own JVM options (a proxy, a trust store) make the JVM say "Picked up ...": not ours.
        env.remove("JAVA_TOOL_OPTIONS");
        env.remove("_JAVA_OPTIONS");
        env.remove("JDK_JAVA_OPTIONS");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(120, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new AssertionError("the first run didn't finish: " + out);
        }
        assertEquals(0, p.exitValue(), out);
        // On a loaded machine a run may say that it has gone on for 5 s: a notice, and no warning of the JVM's.
        return out.lines().filter(l -> !l.startsWith("determino: a run has gone on for ")).toList();
    }

    @Test
    void aFirstRunWithAgentLoadingAllowedPrintsNoWarning() throws Exception {
        assertEquals(List.of("[42, 0]"), firstRun("-XX:+EnableDynamicAgentLoading"));
    }

    /** Accepted: the JDK's own notice of an agent loaded into a running JVM (JEP 451), which the build may allow. */
    @Test
    void withoutTheFlagTheOnlyWarningIsTheJdksAboutTheAgent() throws Exception {
        List<String> lines = firstRun();
        List<String> other = new ArrayList<>();
        for (String l : lines) {
            if (!l.startsWith("WARNING: A Java agent has been loaded dynamically (")
                    && !l.equals("WARNING: If a serviceability tool is in use, please run with -XX:+EnableDynamicAgentLoading to hide this warning")
                    && !l.equals("WARNING: If a serviceability tool is not in use, please run with -Djdk.instrument.traceUsage for more information")
                    && !l.equals("WARNING: Dynamic loading of agents will be disallowed by default in a future release")) {
                other.add(l);
            }
        }
        assertEquals(List.of("[42, 0]"), other, String.join("\n", lines));
        assertEquals(5, lines.size(), String.join("\n", lines));
    }

    /** Two runs whose stack overflows in determino's own walk of it. */
    public static final class Overflows {
        public static void main(String[] args) {
            for (int i = 0; i < 2; i++) {
                System.out.println(Scenario.main(examples.release.HostErrors.RecursionThroughReaders.class)
                        .edition(Edition.E2026_12_TYPICAL)
                        .memoryModel(MemoryModel.SEQUENTIAL)
                        .run(nz.rd.determino.run.Oracle.usual())
                        .label());
            }
        }
    }

    /**
     * Not as the InternalError that JDK 25's StackWalker makes of it ({@code Walks}). Interpreted, where the walker's
     * frames are the large ones that the stack gives under, every time; compiled, it was one JVM in hundreds.
     */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void anOverflowInsideDeterminosWalkOfTheStackIsAStackOverflowError() throws Exception {
        List<String> lines = new ArrayList<>(firstRun(
                Overflows.class,
                "-XX:+EnableDynamicAgentLoading",
                "-Ddetermino.internal.stackSize=524288", // Interpreted, the usual one takes many seconds to fill.
                "-Xint"));
        // The JVM's own notice, on stderr, where a class is loaded on a full stack while an agent is there.
        lines.removeIf(l -> l.startsWith("*** java.lang.instrument ASSERTION FAILED ***"));
        // Interpreted on a busy machine, a run takes longer than the 5 s after which determino says that it goes on.
        lines.removeIf(l -> l.startsWith("determino: a run has gone on for "));
        assertEquals(List.of("java.lang.StackOverflowError", "java.lang.StackOverflowError"), lines);
    }

    /** A first run that a program's thread ends, at the step limit, holding a lock and catching everything. */
    public static final class FirstRunStalls {
        public static void main(String[] args) {
            System.out.println(Scenario.of(examples.KeepsGoing.class, "locking")
                    .edition(Edition.E2026_12_TYPICAL)
                    .stepLimit(2_000)
                    .run(nz.rd.determino.run.Oracle.usual())
                    .kind());
            System.exit(0);
        }
    }

    /**
     * What a run's end needs is loaded before the run: {@code Schedule}, first used on the program's thread as it ended the
     * run, was cut short in reading its version, and neither that run nor any later one in the JVM could end.
     */
    @Test
    void aFirstRunThatStallsEnds(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path out = dir.resolve("out.txt");
        Process p = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-XX:+EnableDynamicAgentLoading",
                        "-cp",
                        System.getProperty("java.class.path"),
                        FirstRunStalls.class.getName())
                .redirectErrorStream(true)
                .redirectOutput(out.toFile())
                .start();
        // A second or two; much longer on a busy machine, and what this is about never ends.
        boolean ended = p.waitFor(5, TimeUnit.MINUTES);
        String where = ended ? "" : threadsOf(p, dir.resolve("threads.txt"));
        p.destroyForcibly().waitFor();
        String said = java.nio.file.Files.readString(out) + where;
        org.junit.jupiter.api.Assertions.assertTrue(ended && said.contains("STEP_LIMIT"), said);
    }

    /** What the JVM's threads are at, for a failure's message. */
    private static String threadsOf(Process jvm, Path to) throws Exception {
        Process p = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "jstack").toString(), Long.toString(jvm.pid()))
                .redirectErrorStream(true)
                .redirectOutput(to.toFile())
                .start();
        p.waitFor(1, TimeUnit.MINUTES);
        p.destroyForcibly().waitFor();
        return "\nnot ended after 5 minutes:\n" + java.nio.file.Files.readString(to);
    }

    /** A program that checks a permission, as logback's start does, in the first run of its JVM. */
    public static final class FirstRunChecksAPermission {
        public static void main(String[] args) {
            System.out.println(Scenario.of(examples.jdk.ChecksAPermission.class, "checks")
                    .edition(Edition.E2026_12_TYPICAL)
                    .run(nz.rd.determino.run.Oracle.usual())
                    .label());
        }
    }

    /** The JDK reads its security policy at the JVM's first check, and looks up a class's origin at its first: no real I/O. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aFirstRunMayCheckAPermission() throws Exception {
        assertEquals(List.of("denied"), firstRun(FirstRunChecksAPermission.class, "-XX:+EnableDynamicAgentLoading"));
    }
}
