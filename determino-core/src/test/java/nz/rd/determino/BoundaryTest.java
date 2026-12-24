package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.PrintStreamLines;
import examples.PrintStreamLocks;
import examples.RealClock;
import examples.VectorLocks;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What is inside the sandbox's control. JDK classes are outside by default; making a surrogate of one brings it inside, its
 * monitors and memory controlled like the guest's own. Every class on the guest's class path is rewritten. Output is
 * written a whole line at a time per thread ({@code Machine}'s per-thread stream), so no line is broken by another
 * thread's. What would run the JDK's concurrency outside (a parallel stream, a lock, a publisher) is refused where it
 * is made, and {@code strictJdk} refuses JDK classes nobody has reviewed.
 */
class BoundaryTest {
    private static Scenario vector(String method, boolean surrogate) {
        Scenario s = Scenario.of(VectorLocks.class, method);
        return surrogate ? s.treat(Treatment.UNDER_TEST, "java.util.Vector") : s;
    }

    private static Set<String> outcomes(Scenario s, int seeds) {
        Set<String> seen = new TreeSet<>();
        for (int seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.3));
            assertEquals(Outcome.Kind.FINISHED, o.kind(), o.label());
            seen.add(o.label());
        }
        return seen;
    }

    // ---- Vector ----

    @Test
    void surrogateVectorMonitorExcludesOtherThreads() {
        assertEquals(Set.of("[1, 2, 3]", "[3, 1, 2]"), outcomes(vector("excludes", true), 30));
    }

    @Test
    void theRealVectorsMethodsTakeTheSandboxsMonitorToo() {
        assertEquals(Set.of("[1, 2, 3]", "[3, 1, 2]"), outcomes(vector("excludes", false), 30));
    }

    @Test
    void surrogateVectorDeadlockIsDetectedInsideVector() {
        Outcome o = vector("deadlock", true).run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.label());
        assertTrue(o.detail().contains("b waits to lock Vector@"), o.detail());
        assertTrue(o.detail().contains("a waits to lock Object@"), o.detail());
    }

    @Test
    void theRealVectorDeadlockIsDetected() {
        Outcome o = vector("deadlock", false).run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.label());
        assertTrue(o.detail().contains("b waits to lock Vector@"), o.detail());
    }

    @Test
    void surrogateVectorIsThreadSafeUnderPreemptionInsideIt() {
        for (long seed = 0; seed < 5; seed++) {
            long[] decisions = new long[2];
            for (boolean surrogate : new boolean[] {false, true}) {
                Outcome o = vector("concurrentAdds", surrogate).run(Oracle.random(seed, 0.3));
                assertEquals("40", o.label());
                decisions[surrogate ? 1 : 0] = o.steps();
            }
            // Inside the boundary, Vector's own code is full of steps. (Steps, not decisions: a decision is only a
            // choice with more than one agent enabled.)
            assertTrue(decisions[1] > decisions[0] * 6 / 5, decisions[0] + " vs " + decisions[1]);
        }
    }

    // ---- PrintStream ----

    private static Scenario main(Class<?> c, boolean surrogate) {
        Scenario s = Scenario.main(c);
        return surrogate ? s.treat(Treatment.UNDER_TEST, "java.io.PrintStream") : s;
    }

    @Test
    void surrogatePrintStreamMonitorExcludesOtherPrinters() {
        assertEquals(Set.of("a1 a2 b", "b a1 a2"), outcomes(main(PrintStreamLocks.class, true), 60));
    }

    @Test
    void surrogatePrintStreamKeepsLinesWhole() {
        for (long seed = 0; seed < 10; seed++) {
            String out = main(PrintStreamLines.class, true).run(Oracle.random(seed, 0.3)).label();
            assertTrue(out.matches("((aaaaaaaa|bbbbbbbb)\\d ?){6}"), out);
        }
    }

    // ---- guest classes ----

    @Test
    void theClockInsideIsTheSandboxs() {
        assertEquals("946684800000" /* 2000-01-01T00:00:00Z */, Scenario.of(RealClock.class, "now").run(Oracle.usual()).label());
    }

    private static Outcome usual(Class<?> c, String method) {
        return Scenario.of(c, method).run(Oracle.usual());
    }

    @Test
    void aClassPathResourceIsReadThroughItsUrlAndTheNetworkIsRefused() {
        // A class-path resource opened through its URL reads the host's file: the class path is the program's own and
        // the same every run, but the URL isn't the class loader's, so it's allowed by name.
        Outcome classPath = Scenario.of(examples.Resources.class, "classPath")
                .realIo(RealIo.DEFAULT.allow("sun.net.www.protocol.file.FileURLConnection")).run(Oracle.usual());
        assertEquals("several manifests, Manifest-Version: 1.0, properties read", classPath.label());
        assertEquals(Outcome.Kind.UNSUPPORTED, usual(examples.Resources.class, "network").kind());
    }

    /**
     * The JVM puts an agent's jar on the class path, and determino's own is one: a run that read every manifest ended
     * {@code UNSUPPORTED} at it, as every Pekko ActorSystem did.
     */
    @Test
    @Tag("reproducer")
    void aRunDoesNotFindTheJarOfDeterminosAgent() {
        assertEquals(
                "0 of determino's agent, the same from the system's loader",
                usual(examples.Resources.class, "everyManifest").label());
    }

    @Test
    void concurrencyLeftOutsideIsRefusedWhereItIsMade() {
        // A parallel stream, java.util.concurrent outside: its work would go to the host's common pool, and whether
        // the lambdas then ran on a pool thread or all on the caller would be the host's timing.
        Outcome parallel = JdkGroups.outside(Scenario.of(examples.Unsupported.class, "parallelStream")).run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, parallel.kind(), parallel.label());
        assertTrue(parallel.detail().contains("java.util.List.parallelStream") && parallel.detail().contains("treat(Treatment.UNDER_TEST, \""),
                parallel.detail());
        // java.util.concurrent.locks is copied with the blocking queues that wait on it (THREAD_SAFE): a lock works.
        assertEquals("locked", usual(examples.Unsupported.class, "lock").label());
        assertEquals("locked", Scenario.of(examples.Unsupported.class, "lock").treat(Treatment.UNDER_TEST, "java.util.concurrent.locks.*").run(Oracle.usual()).label());
        // A SubmissionPublisher runs its subscribers on the common pool: refused by name where it is made, and inside
        // it works.
        Outcome publisher = JdkGroups.outside(Scenario.of(examples.Unsupported.class, "publisher")).run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, publisher.kind(), publisher.label());
        assertTrue(publisher.detail().startsWith("java.util.concurrent.SubmissionPublisher.<init>") && publisher.detail().contains("treat(Treatment.UNDER_TEST, \""),
                publisher.detail());
        assertEquals("got [0, 1, 2]", Scenario.of(examples.Unsupported.class, "publisher").run(Oracle.usual()).label());
    }

    /**
     * The hooks the rewriter puts in where a thread is made ({@code ThreadsRt.threadMade}) are the sandbox's own code,
     * not the JDK's: they once took a JDK call's step and fence, and under {@code strictJdk} ended the run as calls
     * into a JDK class nobody reviewed.
     */
    @Test
    void strictJdkLetsAProgramMakeThreads() {
        Outcome o = Scenario.main(examples.LostUpdate.class).strictJdk().run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.detail());
    }

    @Test
    void strictJdkRejectsUnreviewedJdkClasses() {
        Outcome o = Scenario.of(examples.Unsupported.class, "unreviewedJdk").strictJdk().run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.label());
        assertTrue(o.detail().startsWith("a call to java.util.zip.CRC32.update") && o.detail().contains("strictJdk"), o.detail());
        assertEquals(Outcome.Kind.FINISHED, usual(examples.Unsupported.class, "unreviewedJdk").kind());
    }
}
