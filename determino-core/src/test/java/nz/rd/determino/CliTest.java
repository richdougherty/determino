package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** The sandbox from the command line ({@link Cli}). */
class CliTest {
    private record Result(int status, String out, String err) {}

    private static Result cli(String... argv) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int status = Cli.run(argv, new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(status, lines(out), lines(err));
    }

    /** What was printed, line by line: the CLI ends its lines as the host does, \r\n on Windows. */
    private static String lines(ByteArrayOutputStream printed) {
        return printed.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n");
    }

    @Test
    void runsAMainAndPrintsWhatItPrinted() throws Exception {
        Result r = cli("examples.HelloWorld");
        assertEquals(new Result(0, "Hello, world!\nGoodbye, world!\n", ""), r);
    }

    /** A program's own non-zero status is 1, whatever it is, so that it can't be taken for one of determino's: stderr says which. */
    @Test
    void theProgramsExitStatusIsOneAndSaid() throws Exception {
        Result r = cli("examples.Exits");
        assertEquals(Cli.EXITED, r.status(), r.toString());
        assertEquals("before\n", r.out());
        assertTrue(r.err().startsWith("--- EXITED: status 3\n"), r.err());
    }

    /**
     * The outcome keeps the program's whole status ({@code Outcome.exitStatus}); the command line's exit status masks
     * it to eight bits, as a process's parent sees it: {@code System.exit(256)} is 0, {@code 300} is 44, so 1.
     */
    @Test
    void theOutcomeKeepsTheWholeStatusAndTheCommandLineMasksIt() throws Exception {
        nz.rd.determino.run.Outcome o = Scenario.main(examples.ExitsWith.class, "300").run(nz.rd.determino.run.Oracle.usual());
        assertEquals(nz.rd.determino.run.Outcome.Kind.EXITED, o.kind(), o.toString());
        assertEquals(java.util.OptionalInt.of(300), o.exitStatus());
        assertEquals("status 300", o.detail());
        assertEquals(Cli.EXITED, cli("examples.ExitsWith", "300").status());
        assertEquals(Cli.OK, cli("examples.ExitsWith", "256").status());
    }

    @Test
    void loopRulesAreOptions() throws Exception {
        Result r = cli("--spin-loop", "examples.HelloWorld#main", "--working-loop", "examples.HelloWorld#main:3", "--without", "spinHeuristic",
                "examples.HelloWorld");
        assertEquals(new Result(0, "Hello, world!\nGoodbye, world!\n", ""), r);
        Result more = cli("--spin-loop", "examples.HelloWorld#main[1]", "--aggressive-spins", "examples.*", "--with", "strictStalls", "examples.HelloWorld");
        assertEquals(new Result(0, "Hello, world!\nGoodbye, world!\n", ""), more);
        Result bad = cli("--spin-loop", "HelloWorld", "examples.HelloWorld");
        assertEquals(Cli.USAGE_ERROR, bad.status(), bad.toString());
        assertTrue(bad.err().startsWith("--spin-loop: a loop rule is"), bad.err());
    }

    @Test
    void eachWayARunEndsHasItsOwnStatus() throws Exception {
        Result threw = cli("examples.Throws");
        assertEquals(Cli.THREW, threw.status(), threw.toString());
        assertTrue(threw.err().startsWith("--- THREW: main: examples.Throws$Failed: checked 0\nexamples.Throws$Failed: checked 0\n\tat examples.Throws.check("),
                threw.err());
        assertTrue(threw.err().contains("Caused by: java.lang.NumberFormatException"), threw.err());
        Result uncaught = cli("examples.Uncaught");
        assertEquals(Cli.UNCAUGHT, uncaught.status(), uncaught.toString());
        assertTrue(uncaught.err().startsWith("--- uncaught in thread \"Thread-0\":\njava.lang.IllegalStateException: boom\n\tat examples.Uncaught.lambda$main"),
                uncaught.err());
        assertEquals(Cli.DEADLOCK, cli("examples.Deadlock").status());
        assertEquals(java.util.Set.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), java.util.Set.of(Cli.OK, Cli.EXITED, Cli.USAGE_ERROR, Cli.THREW, Cli.UNCAUGHT,
                Cli.DEADLOCK, Cli.LOST_CONTROL, Cli.TIME_LIMIT, Cli.STEP_LIMIT, Cli.UNSUPPORTED, Cli.DIVERGED, Cli.PRUNED,
                Cli.CONCURRENT_USE));
    }

    @Test
    void aSearchThatFindsAFailureSaysSoInItsStatus() throws Exception {
        Result deadlock = cli("--explore", "1", "examples.Deadlock");
        assertEquals(Cli.DEADLOCK, deadlock.status(), deadlock.toString());
        Result uncaught = cli("--explore", "1", "examples.Uncaught");
        assertEquals(Cli.UNCAUGHT, uncaught.status(), uncaught.toString());
        assertTrue(uncaught.out().contains("\n    uncaught in thread \"Thread-0\": java.lang.IllegalStateException: boom\n    replay: "), uncaught.out());
    }

    /**
     * {@code --seeds} runs several seeds. A line on standard error names each run's seed and how it ended; the output
     * printed is the last run's, the one that stopped them if one did (1,000 outputs for
     * {@code --seeds 1000} would be too many). A run that doesn't end cleanly stops the rest.
     */
    @Test
    void seedsPrintTheLastRunsOutputAndNameEachSeed() throws Exception {
        Result one = cli("--seed", "1", "examples.SeedEcho");
        Result three = cli("--seed", "1", "--seeds", "3", "examples.SeedEcho");
        assertEquals(0, three.status(), three.toString());
        assertEquals("--- seed 1: FINISHED\n--- seed 2: FINISHED\n--- seed 3: FINISHED\n", three.err());
        assertEquals(one.out(), three.out(), "one run's output: the program prints the same line under every seed");
        Result stops = cli("--seed", "1", "--seeds", "3", "examples.Exits");
        assertEquals(Cli.EXITED, stops.status(), stops.toString());
        assertTrue(stops.err().startsWith("--- seed 1: EXITED\n--- EXITED: status 3\n"), stops.err());
        assertEquals("before\n", stops.out());
    }

    /** The usual schedule and a search of the others. */
    @Test
    void theUsualScheduleAndASearchOfTheOthers() throws Exception {
        assertEquals("200\n", cli("examples.RacyCounter").out());
        Result r = cli("--explore", "1", "examples.RacyCounter");
        assertEquals(0, r.status(), r.toString());
        assertTrue(r.out().contains("\n200\n") && r.out().lines().filter(l -> l.matches("\\d+")).count() > 1, r.out());
        // Each outcome's schedule replays it.
        java.util.List<String> lines = r.out().lines().toList();
        for (int i = 1; i + 1 < lines.size(); i += 2) {
            String schedule = lines.get(i + 1).substring("    replay: ".length());
            // Spaces before a description, as the JUnit message has them: no tab to paste into a shell.
            assertTrue(!schedule.contains("\t") && (i == 1 || schedule.contains("    # ")), schedule);
            assertEquals(lines.get(i) + "\n", cli("--replay", schedule, "examples.RacyCounter").out(), schedule);
        }
        assertTrue(cli("--explore", "1", "--max-runs", "1", "examples.RacyCounter").out().startsWith("1 outcome(s) in 1 run(s) (stopped early)"));
    }

    @Test
    void aRunThatDoesntFinishSaysHowToReplayIt() throws Exception {
        Result r = cli("--seed", "0", "--seeds", "20", "examples.Deadlock");
        assertEquals(Cli.DEADLOCK, r.status(), r.toString());
        assertTrue(r.err().startsWith("--- seed 0: DEADLOCK\n--- DEADLOCK"), r.err());
        String schedule = r.err().lines().filter(l -> l.startsWith("--- replay: ")).findFirst().orElseThrow().substring("--- replay: ".length());
        assertTrue(cli("--replay", schedule, "examples.Deadlock").err().startsWith("--- DEADLOCK"));
        // It says the options it ran under, which the schedule carries too; a replay under others warns first.
        String options = "SEQUENTIAL 2026-12-typical";
        assertTrue(r.err().contains("\n--- options: " + options + "\n--- replay: "), r.err());
        assertTrue(schedule.startsWith("determino schedule 1\\n# edition: 2026-12-typical\\n# engine: " + nz.rd.determino.run.Schedule.ENGINE
                + "\\n# options: " + options + "\\n"), schedule);
        String other = cli("--replay", schedule, "--with", "strictStalls", "examples.Deadlock").err();
        assertTrue(other.startsWith("--- warning: the schedule was recorded under other options: " + options + "; replayed under: SEQUENTIAL 2026-12-typical strictStalls"
                + "\n--- DEADLOCK"), other);
        assertEquals("1 outcome(s) in 1 run(s) (stopped early); options: " + options,
                cli("--explore", "1", "--max-runs", "1", "examples.RacyCounter").out().lines().findFirst().orElseThrow());
    }

    /**
     * A replay runs under the edition its schedule records: no warning when those are the options it was recorded
     * under, and the options it says are those.
     */
    @Test
    void aReplayUnderTheSchedulesEditionDoesNotWarn() throws Exception {
        Result r = cli("--edition", "2026-12-minimal", "--seed", "0", "--seeds", "20", "examples.Deadlock");
        assertEquals(Cli.DEADLOCK, r.status(), r.toString());
        String schedule = r.err().lines().filter(l -> l.startsWith("--- replay: ")).findFirst().orElseThrow().substring("--- replay: ".length());
        String replayed = cli("--replay", schedule, "examples.Deadlock").err();
        assertTrue(replayed.startsWith("--- DEADLOCK") && replayed.contains("\n--- options: SEQUENTIAL 2026-12-minimal\n"), replayed);
    }

    /** Any option of the table by name, the limits by flags of their own, and treatment rules by --treat. */
    @Test
    void optionsByName() throws Exception {
        Result r = cli("--explore", "1", "--max-runs", "1", "--memory-model", "x86-64", "--with", "compilerReorderings", "--with", "processors=4", "--without", "loadBuffering",
                "--treat", "java.util.concurrent.*=UNDER_TEST", "--step-limit", "5000", "--time-limit", "2s", "--treat", "java.util.HashMap=UNDER_TEST",
                "--treat", "java.util.TreeMap=UNDER_TEST",
                "examples.RacyCounter");
        assertEquals("1 outcome(s) in 1 run(s) (stopped early); options: X86_64 2026-12-typical treat(java.util.concurrent.*)=UNDER_TEST"
                + " treat(java.util.HashMap)=UNDER_TEST treat(java.util.TreeMap)=UNDER_TEST loadBuffering=false processors=4 stepLimit=5000"
                + " timeLimit=PT2S", r.out().lines().findFirst().orElseThrow());
        Result unknown = cli("--with", "loadBufering", "examples.HelloWorld");
        assertEquals(Cli.USAGE_ERROR, unknown.status());
        assertTrue(unknown.err().startsWith("--with: no option loadBufering: one of state, steps, ordering, concurrentUse, memoryModel, loadBuffering, "), unknown.err());
        Result valued = cli("--without", "processors", "examples.HelloWorld");
        assertEquals(Cli.USAGE_ERROR, valued.status());
        assertTrue(valued.err().startsWith("--without: processors takes a value"), valued.err());
        Result limit = cli("--time-limit", "soon", "examples.HelloWorld");
        assertEquals(Cli.USAGE_ERROR, limit.status());
        assertTrue(limit.err().startsWith("--time-limit: timeLimit=soon: a duration is"), limit.err());
        // Refused by the model, before anything runs.
        Result refused = cli("--with", "wordTearing", "--memory-model", "x86-64", "examples.HelloWorld");
        assertEquals(Cli.USAGE_ERROR, refused.status());
        assertTrue(refused.err().startsWith("wordTearing() is a 32-bit JVM's"), refused.err());
    }

    /** Edition by name; --with and --without win over them, wherever given. */
    @Test
    void editionByName() throws Exception {
        Result r = cli("--without", "loadBuffering", "--explore", "1", "--max-runs", "1", "--memory-model", "arm64", "--edition", "2026-12-maximal",
                "examples.RacyCounter");
        assertEquals("1 outcome(s) in 1 run(s) (stopped early); options: ARM64 2026-12-maximal loadBuffering=false", r.out().lines().findFirst().orElseThrow());
        Result unknown = cli("--edition", "most", "examples.HelloWorld");
        assertEquals(Cli.USAGE_ERROR, unknown.status());
        assertTrue(unknown.err().startsWith("--edition most: latest, 2026-12-minimal, 2026-12-typical, 2026-12-maximal"), unknown.err());
    }

    @Test
    void badArgumentsSaySo() throws Exception {
        assertEquals(2, cli().status());
        assertEquals(2, cli("--nope", "examples.HelloWorld").status());
        assertEquals(2, cli("--seed").status());
        Result notANumber = cli("--seed", "x", "examples.HelloWorld");
        assertEquals(2, notANumber.status());
        assertTrue(notANumber.err().startsWith("--seed takes a number, not x"), notANumber.err());
        assertEquals(2, cli("--seed", "1", "--explore", "1", "examples.HelloWorld").status());
        assertEquals(2, cli("--seeds", "3", "examples.HelloWorld").status());
        assertEquals(2, cli("--max-runs", "3", "examples.HelloWorld").status());
        assertEquals(2, cli("--spins", "every", "examples.HelloWorld").status());
        Result badSpins = cli("--explore", "1", "--spins", "sometimes", "examples.HelloWorld");
        assertEquals(2, badSpins.status());
        assertTrue(badSpins.err().startsWith("--spins sometimes: takes every, fibonacci or doubling"), badSpins.err());
        assertEquals(0, cli("--explore", "1", "--spins", "EVERY", "examples.HelloWorld").status());
        assertEquals(2, cli("--memory-model", "x86-64", "--memory-model", "arm64", "examples.HelloWorld").status());
        assertEquals(2, cli("--memory-model", "x86", "examples.HelloWorld").status());
        assertEquals(0, cli("--memory-model", "jmm", "--with", "dependencyOrdering", "examples.HelloWorld").status());
        assertEquals(2, cli("--replay", "not a schedule", "examples.HelloWorld").status());
        Result missing = cli("examples.NoSuchClass");
        assertEquals(2, missing.status());
        assertTrue(missing.err().startsWith("no class examples.NoSuchClass"), missing.err());
    }

    /**
     * A main class without a {@code static void main(String[])} is a usage error, as the java launcher's "Main method
     * not found": before, the run was made and ended {@code THREW} with a {@code NoSuchMethodException} (status 3, a
     * replay line and all), as if the program had failed.
     */
    @Test
    void aMainClassWithoutMainIsAUsageError() throws Exception {
        Result r = cli("examples.Randomness");
        assertEquals(Cli.USAGE_ERROR, r.status(), r.toString());
        assertTrue(r.err().startsWith("examples.Randomness has no method main with 1 parameter(s) (a main class has a static void main(String[]))\n"), r.err());
        assertEquals("", r.out());
    }

    /**
     * A failure of determino's own before anything ran is 2 with the reason, not 1 with a stack trace: 1 is the
     * program's own status, and the Javadoc keeps it so that the two can't be confused. A class path entry that isn't a
     * path (the NUL byte here; on Windows, any of {@code <>:"|?*}), an empty {@code --replay} (an empty schedule is
     * the usual order, so the program ran, silently), and a JVM determino can't vouch for.
     */
    @Test
    void determinosOwnFailuresBeforeARunAreUsageErrors() throws Exception {
        Result path = cli("-cp", "\u0000bad", "examples.HelloWorld");
        assertEquals(Cli.USAGE_ERROR, path.status(), path.toString());
        // The JDK's own words for it: "Nul character not allowed" on Linux and macOS, "Illegal char <\0>" on Windows.
        String why;
        try {
            java.nio.file.Path.of("\u0000bad");
            throw new AssertionError("a NUL is a path here");
        } catch (java.nio.file.InvalidPathException e) {
            why = e.getMessage();
        }
        assertTrue(path.err().startsWith("-cp: " + why), path.err());
        Result replay = cli("--replay", "", "examples.HelloWorld");
        assertEquals(Cli.USAGE_ERROR, replay.status(), replay.toString());
        assertTrue(replay.err().startsWith("--replay needs a schedule"), replay.err());
        assertEquals("", replay.out(), "nothing ran");
    }

    /**
     * A failure of determino's own once runs had begun is 13, not 2, which says nothing ran. Standard output that
     * fails as the run's output is printed stands for one here.
     */
    @Test
    void determinosOwnFailureAfterARunIsNotAUsageError() throws Exception {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(new ByteArrayOutputStream()) {
            @Override
            public void println(String line) {
                throw new IllegalStateException("standard output failed");
            }
        };
        int status = Cli.run(new String[] {"examples.HelloWorld"}, out, new PrintStream(err, true, StandardCharsets.UTF_8));
        String e = lines(err);
        assertEquals(Cli.FAILED, status, e);
        assertTrue(e.startsWith("determino: failed after runs began: java.lang.IllegalStateException: standard output failed\n"), e);
    }

    /** This JVM on an operating system determino hasn't reviewed the JDK's natives for: the reason, no stack trace, 2. */
    @Test
    void anUnsupportedJvmIsRefusedWithTheReason() throws Exception {
        String os = System.getProperty("os.name");
        java.lang.reflect.Field checked = nz.rd.determino.internal.host.JdkSupport.class.getDeclaredField("checked");
        checked.setAccessible(true);
        try {
            System.setProperty("os.name", "FreeBSD 14.2");
            checked.setBoolean(null, false);
            Result r = cli("examples.HelloWorld");
            assertEquals(Cli.USAGE_ERROR, r.status(), r.toString());
            assertTrue(r.err().startsWith(nz.rd.determino.internal.host.JdkSupport.unsupportedSystem("FreeBSD 14.2")), r.err());
            assertTrue(!r.err().contains("\tat ") && !r.err().contains("usage:"), r.err());
            assertEquals("", r.out(), "nothing ran");
        } finally {
            System.setProperty("os.name", os);
            checked.setBoolean(null, false);
        }
    }

    /**
     * {@code -cp dir/*} is every jar in the directory, as the {@code java} launcher takes it; {@code dir/name*} is a
     * path, as it is for the launcher.
     */
    @Test
    void aClassPathWildcardIsEveryJarInTheDirectory(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        javax.tools.JavaCompiler javac = javax.tools.ToolProvider.getSystemJavaCompiler();
        java.nio.file.Path src = dir.resolve("OnlyInJar.java");
        java.nio.file.Files.writeString(src, "package only; public class OnlyInJar { public static void main(String[] a) { System.out.println(\"from the jar\"); } }");
        java.nio.file.Path classes = dir.resolve("classes");
        java.nio.file.Files.createDirectories(classes);
        assertEquals(0, javac.run(null, null, null, "-d", classes.toString(), src.toString()));
        java.nio.file.Path lib = dir.resolve("lib");
        java.nio.file.Files.createDirectories(lib);
        try (var jar = new java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(lib.resolve("only.jar")))) {
            jar.putNextEntry(new java.util.jar.JarEntry("only/OnlyInJar.class"));
            java.nio.file.Files.copy(classes.resolve("only/OnlyInJar.class"), jar);
            jar.closeEntry();
        }
        java.nio.file.Files.writeString(lib.resolve("not-a-jar.txt"), "ignored");
        Result r = cli("-cp", lib + "/*", "only.OnlyInJar");
        assertEquals(0, r.status(), r.toString());
        assertEquals("from the jar\n", r.out());
        // A directory with no jars gives none, as the launcher's does: then the class isn't found, and the error says so.
        Result none = cli("-cp", dir.resolve("empty") + "/*", "only.OnlyInJar");
        assertEquals(Cli.USAGE_ERROR, none.status(), none.toString());
        assertTrue(none.err().startsWith("no class only.OnlyInJar on the class path"), none.err());
        // Only a last component that is * alone is a wildcard: classes* is the directory of that name, not the jars
        // in a directory classes (which isn't there). Not on Windows, where no file's name has a *.
        if (java.io.File.separatorChar == '\\') {
            return;
        }
        java.nio.file.Path star = dir.resolve("classes*");
        java.nio.file.Files.move(classes, star);
        Result literal = cli("-cp", star.toString(), "only.OnlyInJar");
        assertEquals(0, literal.status(), literal.toString());
        assertEquals("from the jar\n", literal.out());
    }

    /**
     * A main class that determino's own class path has too still runs with {@code -cp}'s classes: the program's loader
     * is the command line's, not the main class's.
     */
    @Test
    void aMainClassOnDeterminosClassPathStillSeesTheClassPath(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        javax.tools.JavaCompiler javac = javax.tools.ToolProvider.getSystemJavaCompiler();
        java.nio.file.Path src = dir.resolve("Extra.java");
        java.nio.file.Files.writeString(src, "package only; public class Extra {}");
        java.nio.file.Path classes = dir.resolve("classes");
        java.nio.file.Files.createDirectories(classes);
        assertEquals(0, javac.run(null, null, null, "-d", classes.toString(), src.toString()));
        Result r = cli("-cp", classes.toString(), "examples.LoadsNamed", "only.Extra");
        assertEquals(new Result(0, "only.Extra\n", ""), r);
    }

    /** A malformed {@code -Ddetermino.*} property is a usage error that names it, with no hint about main methods. */
    @Test
    void aBadBuildPropertyIsNotCalledAMissingMain() throws Exception {
        String before = System.getProperty("determino.memoryModel");
        System.setProperty("determino.memoryModel", "nonsense");
        try {
            Result r = cli("examples.HelloWorld");
            assertEquals(Cli.USAGE_ERROR, r.status(), r.toString());
            assertTrue(r.err().startsWith("determino.memoryModel=nonsense: one of "), r.err());
            assertTrue(!r.err().contains("static void main"), r.err());
        } finally {
            if (before == null) {
                System.clearProperty("determino.memoryModel");
            } else {
                System.setProperty("determino.memoryModel", before);
            }
        }
    }

    /** --with and --without take a scope, as the usage text says. */
    @Test
    void withAndWithoutTakeAScope() throws Exception {
        Result r = cli("--explore", "1", "--max-runs", "1", "--memory-model", "x86-64",
                "--with", "hoistedReads(examples.*)=true", "--without", "loadBuffering(examples.RacyCounter)", "examples.RacyCounter");
        assertEquals(0, r.status(), r.err());
        String options = r.out().lines().findFirst().orElseThrow();
        assertTrue(options.contains(" hoistedReads(examples.*)"), options);
        assertTrue(options.contains("loadBuffering(examples.RacyCounter)=false"), options);
    }

    @Test
    void helpPrintsTheUsageAndRunsNothing() throws Exception {
        Result r = cli("--help", "examples.HelloWorld");
        assertEquals(0, r.status());
        assertTrue(r.out().startsWith("usage: "), r.out());
    }
}
