package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.FastThrows;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Once HotSpot has compiled a method that throws a {@code NullPointerException} (or one of four others) often, it throws one
 * it made beforehand, with no message and no stack trace: a program that looks at either then has another outcome in a later
 * run of the same JVM. {@code -XX:-OmitStackTraceInFastThrow} turns that off. A running JVM can't, so it is the build's to
 * pass, as determino's own does, and determino says so when it meets one. Here in JVMs of their own.
 */
class FastThrowTest {
    /** Runs in the JVM that a test starts: so many runs, or until the user is told. */
    public static final class Main {
        public static void main(String[] args) {
            Scenario s =
                    switch (args[0]) {
                        case "own" -> Scenario.of(FastThrows.class, "own", 0);
                        case "ends" -> Scenario.of(FastThrows.class, "ends", 500);
                        default -> Scenario.of(FastThrows.class, "caught", args[0], 3_000);
                    };
            PrintStream err = System.err;
            ByteArrayOutputStream said = new ByteArrayOutputStream();
            System.setErr(new PrintStream(said, true));
            Set<String> labels = new TreeSet<>();
            int runs = Integer.parseInt(args[1]);
            for (int i = 0; i < runs && !said.toString().contains(NOTICE); i++) {
                labels.add(s.run(Oracle.usual()).label());
            }
            err.print(said);
            System.out.println("outcomes " + labels);
            System.exit(0);
        }
    }

    private static final String NOTICE = "Start the JVM with -XX:-OmitStackTraceInFastThrow";

    private record Ran(String outcomes, List<String> notices) {}

    private static Ran run(String flag, String what, int runs) throws Exception {
        ProcessBuilder command = new ProcessBuilder(
                        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-XX:+EnableDynamicAgentLoading",
                        flag,
                        "-cp",
                        System.getProperty("java.class.path"),
                        Main.class.getName(),
                        what,
                        "" + runs)
                .redirectErrorStream(true);
        Process p = command.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), out);
        List<String> lines = out.lines().toList();
        return new Ran(
                lines.stream().filter(l -> l.startsWith("outcomes ")).findFirst().orElse(out),
                lines.stream().filter(l -> l.contains(NOTICE)).toList());
    }

    private static final Map<FastThrows.Kind, String> NAMES = Map.of(
            FastThrows.Kind.NULL, "a NullPointerException",
            FastThrows.Kind.DIVISION, "an ArithmeticException",
            FastThrows.Kind.CAST, "a ClassCastException");

    @Test
    @Tag("reproducer")
    void withTheFlagAnExceptionThrownOftenIsTheSameInEveryRun() throws Exception {
        assertEquals(
                new Ran("outcomes [NullPointerException true true]", List.of()),
                run("-XX:-OmitStackTraceInFastThrow", "NULL", 150));
    }

    /**
     * HotSpot's default. Whether an outcome differs too depends on where the check falls that compares a run on reused
     * classes with one on new ones: it sees the difference, and leaves such a run out.
     */
    @ParameterizedTest
    @EnumSource(FastThrows.Kind.class)
    @Tag("reproducer")
    void withoutTheFlagTheUserIsToldOnceOfAnExceptionWithoutItsMessage(FastThrows.Kind kind) throws Exception {
        Ran r = run("-XX:+OmitStackTraceInFastThrow", kind.name(), 2_000);
        assertEquals(1, r.notices().size(), r.outcomes());
        assertTrue(r.notices().get(0).startsWith("determino: the program got " + NAMES.get(kind) + " without"), r.toString());
    }

    @Test
    @Tag("reproducer")
    void theUserIsToldOfOneThatEndsTheRun() throws Exception {
        Ran r = run("-XX:+OmitStackTraceInFastThrow", "ends", 2_000);
        assertEquals(1, r.notices().size(), r.outcomes());
        assertTrue(r.notices().get(0).startsWith("determino: the program got a NullPointerException without"), r.toString());
    }

    @Test
    void nothingIsSaidOfOneTheProgramMadeSo() throws Exception {
        assertEquals(
                new Ran("outcomes [NullPointerException false false]", List.of()),
                run("-XX:+OmitStackTraceInFastThrow", "own", 3));
    }

    /** This build passes it, or the suite's own runs could differ. */
    @Test
    void thisBuildPassesTheFlag() {
        assertTrue(java.lang.management.ManagementFactory.getRuntimeMXBean()
                .getInputArguments()
                .contains("-XX:-OmitStackTraceInFastThrow"));
    }
}
