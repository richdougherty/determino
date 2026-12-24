package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What the API says when it is given something it can't take: the option and the value, in the option's own words,
 * and the argument a null reached. Before, {@code processors=abc} was answered with Java's ("For input string:
 * "abc""), {@code faults=OUT_OF_MEMORY,0.01} the same (where the form wanted the probability first), and a null with
 * a JDK message naming a local ("Cannot read the array length because "args" is null").
 */
class ApiMessagesTest {
    @Test
    void aValueAnOptionCantReadIsRefusedInItsOwnWords() {
        Scenario s = Scenario.main(examples.HelloWorld.class);
        assertEquals("processors=abc: a whole number, not abc", assertThrows(IllegalArgumentException.class, () -> Option.with(s, "processors=abc")).getMessage());
        assertEquals("historyDepth=x: a whole number, not x", assertThrows(IllegalArgumentException.class, () -> Option.with(s, "historyDepth=x")).getMessage());
        assertEquals(
                "faults=OUT_OF_MEMORY,0.01: the probability comes first (0 to 1), not OUT_OF_MEMORY; the form is"
                        + " PROBABILITY,KIND,... or PROBABILITY,THREADS,KIND,..., as 0.01,OUT_OF_MEMORY or 0.01,!main,OUT_OF_MEMORY",
                assertThrows(IllegalArgumentException.class, () -> Option.with(s, "faults=OUT_OF_MEMORY,0.01")).getMessage());
        // A misspelt kind where one goes: taken for a thread pattern, and then no kind is named.
        assertEquals("faults=0.01,OUT_OF_MEM: OUT_OF_MEM is no fault (" + String.join(", ", java.util.Arrays.stream(Fault.values()).map(Enum::name).toList())
                        + "), and a thread pattern there needs a kind after it: PROBABILITY,THREADS,KIND,...",
                assertThrows(IllegalArgumentException.class, () -> Option.with(s, "faults=0.01,OUT_OF_MEM")).getMessage());
        assertTrueStarts("faults=0.01,!main,OUT_OF_MEM: no fault OUT_OF_MEM: one of OUT_OF_MEMORY, STACK_OVERFLOW",
                assertThrows(IllegalArgumentException.class, () -> Option.with(s, "faults=0.01,!main,OUT_OF_MEM")).getMessage());
        assertEquals("a rule, as text: name, name=value, name(scope) or name(scope)=value",
                assertThrows(NullPointerException.class, () -> Option.with(s, null)).getMessage());
    }

    @Test
    void aNullIsRefusedNamingTheArgument() {
        Scenario s = Scenario.main(examples.HelloWorld.class);
        assertEquals("args: the method's arguments, none as an empty array",
                assertThrows(NullPointerException.class, () -> Scenario.of(examples.HelloWorld.class, "main", (Object[]) null)).getMessage());
        assertEquals("spinLoop: a loop rule, as pkg.Class#method[n]", assertThrows(NullPointerException.class, () -> s.spinLoop(null)).getMessage());
        assertEquals("workingLoop: a loop rule, as pkg.Class#method[n]", assertThrows(NullPointerException.class, () -> s.workingLoop(null)).getMessage());
        assertEquals("aggressiveSpins: a loop rule, as pkg.Class#method[n]", assertThrows(NullPointerException.class, () -> s.aggressiveSpins(null)).getMessage());
        assertEquals("timeLimit: a duration, as Duration.ofSeconds(5)", assertThrows(NullPointerException.class, () -> s.timeLimit(null)).getMessage());
        assertEquals("file: the file's path, as /work/a.txt", assertThrows(NullPointerException.class, () -> s.file(null, "x")).getMessage());
        assertEquals("file: the file's content, \"\" for an empty file", assertThrows(NullPointerException.class, () -> s.file("/x", null)).getMessage());
        assertEquals("treatment", assertThrows(NullPointerException.class, () -> s.treat(null, "com.acme.**")).getMessage());
    }

    private static String refused(Scenario s) {
        return assertThrows(IllegalArgumentException.class, () -> s.run(Oracle.usual())).getMessage();
    }

    /** A scope with no {@code *} names a class: a package given so is refused, as it would change nothing. */
    @Test
    @Tag("reproducer")
    void aPackageGivenAsAClassIsRefused() {
        Scenario s = Scenario.main(examples.HelloWorld.class);
        assertEquals(
                "treat(java.util.concurrent) is refused: java.util.concurrent is a package, and the scope names a class. Write"
                        + " \"java.util.concurrent.**\" (the package and its subpackages) or \"java.util.concurrent.*\" (the package)",
                refused(s.treat(Treatment.UNDER_TEST, "java.util.concurrent")));
        assertTrueStarts("treat(examples.jdk) is refused: examples.jdk is a package", refused(s.treat(Treatment.THREAD_SAFE, "examples.jdk")));
        assertTrueStarts("memoryModel(examples.jdk) is refused: examples.jdk is a package", refused(s.memoryModel("examples.jdk", MemoryModel.SEQUENTIAL)));
    }

    /** A class that isn't there is no error (another version of the library may have it), but it is said, once. */
    @Test
    @Tag("reproducer")
    void aScopeThatNamesNoClassIsWarnedOf() {
        java.io.PrintStream was = Sandbox.warningTo;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        Sandbox.warningTo = new java.io.PrintStream(out, true);
        try {
            Scenario s = Scenario.main(examples.HelloWorld.class).treat(Treatment.THREAD_SAFE, "com.acme.Cahce", "examples.jdk.PoolsAlone");
            s.run(Oracle.usual());
            s.run(Oracle.usual());
        } finally {
            Sandbox.warningTo = was;
        }
        assertEquals(
                java.util.List.of("determino: treat(com.acme.Cahce) changes nothing: there is no class com.acme.Cahce on the"
                        + " program's class path or in this JDK"),
                out.toString().lines().filter(l -> l.contains("treat(")).toList());
    }

    /**
     * The pool's copy doesn't verify without its tasks' and its workers', nor from JDK 25 its scheduler's ({@code
     * VerifyError}): refused, naming them.
     */
    @Test
    @Tag("reproducer")
    void aForkJoinPoolComesInsideWithItsTasksAndWorkers() {
        Scenario s = JdkGroups.outside(Scenario.of(examples.jdk.PoolsAlone.class, "pool").edition(Edition.E2026_12_TYPICAL));
        String pool = "java.util.concurrent.ForkJoinPool", task = "java.util.concurrent.ForkJoinTask";
        assertTrueStarts(pool + " is inside and " + task + " is not", refused(s.treat(Treatment.UNDER_TEST, pool)));
        assertTrueStarts(pool + " is inside and java.util.concurrent.ForkJoinWorkerThread is not", refused(s.treat(Treatment.UNDER_TEST, pool, task)));
        String worker = "java.util.concurrent.ForkJoinWorkerThread", scheduler = "java.util.concurrent.DelayScheduler";
        Scenario three = s.treat(Treatment.UNDER_TEST, pool, task, worker);
        if (Runtime.version().feature() >= 25) {
            assertTrueStarts(pool + " is inside and " + scheduler + " is not", refused(three));
            assertEquals("7", s.treat(Treatment.UNDER_TEST, pool, task, worker, scheduler).run(Oracle.usual()).label());
        } else {
            assertEquals("7", three.run(Oracle.usual()).label());
        }
    }

    /** CompletableFuture inside, the pool outside: the task would run on the host's threads, for a DEADLOCK or a LOST_CONTROL. */
    @Test
    @Tag("reproducer")
    void aCopyThatGivesATaskToTheHostsPoolIsUnsupported() {
        String label = JdkGroups.outside(Scenario.of(examples.jdk.PoolsAlone.class, "future").edition(Edition.E2026_12_TYPICAL))
                .treat(Treatment.UNDER_TEST, "java.util.concurrent.CompletableFuture")
                .run(Oracle.usual())
                .label();
        assertTrueStarts("UNSUPPORTED(CompletableFuture.asyncSupplyStage:", label);
        assertTrue(label.contains("gives a task to a java.util.concurrent.ForkJoinPool"), label);
    }

    private static void assertTrueStarts(String prefix, String actual) {
        assertTrue(actual.startsWith(prefix), actual);
    }

    private static void assertTrue(boolean b, String message) {
        if (!b) {
            throw new AssertionError(message);
        }
    }
}
