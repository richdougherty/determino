package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.KeepsGoing;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a run leaves behind on the host once it is over: nothing. */
@Tag("reproducer")
class EndOfRunTest {
    /**
     * A run ends by throwing through its threads. One that caught that, as everything else, and went on, kept its host
     * thread, and a processor busy, until the JVM ended.
     */
    @ParameterizedTest
    @ValueSource(strings = {"sleeping", "locking", "finishing", "leavingByFinally", "unlocking"})
    void aThreadThatCatchesEverythingEndsWithItsRun(String program) throws Exception {
        for (int i = 0; i < 3; i++) {
            Outcome cutOff = Scenario.of(KeepsGoing.class, program).stepLimit(50).run(Oracle.usual());
            assertEquals(Outcome.Kind.STEP_LIMIT, cutOff.kind());
            // With steps to spare, one that sleeps between its turns is left to it after a minute.
            Outcome left = Scenario.of(KeepsGoing.class, program).stepLimit(2_000).run(Oracle.usual());
            assertEquals(program.equals("locking") ? Outcome.Kind.STEP_LIMIT : Outcome.Kind.FINISHED, left.kind());
        }
        assertEquals(List.of(), left("determino-t."));
    }

    /**
     * A run that ended on the step of an unlock in the JDK's own {@code synchronized} threw out of it after the real
     * monitor was let go. The handler javac makes for the block let it go again, which throws, and covers itself: the
     * thread went round for ever. Wherever the run ends, then: some of these limits are an unlock.
     */
    @Test
    void aThreadCutOffAsItLeavesTheJdksOwnLockEndsWithItsRun() throws Exception {
        for (int limit = 100; limit < 140; limit++) {
            Outcome o = Scenario.of(KeepsGoing.class, "printing").stepLimit(limit).run(Oracle.usual());
            assertEquals(Outcome.Kind.STEP_LIMIT, o.kind(), o.label());
        }
        assertEquals(List.of(), left("determino-t."));
    }

    /** The same, cut off by the program's end, and by a search that has seen the rest of a schedule. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "search"})
    void aDaemonCutOffAsItLeavesTheJdksOwnLockEndsWithItsRun(String how) throws Exception {
        Scenario logging = Scenario.of(KeepsGoing.class, "logging").stepLimit(20_000);
        if (how.equals("search")) {
            logging.explore(2, Reduction.NEEDED_DEPARTURES, 2_000);
        } else {
            for (long seed = 0; seed < 300; seed++) {
                assertEquals(Outcome.Kind.FINISHED, logging.run(Oracle.random(seed, 0.1)).kind());
            }
        }
        assertEquals(List.of(), left("determino-t."));
    }

    /** The thread that writes snapshots holds on to the run: it ends with it, not after its next interval. */
    @Test
    void theSnapshotThreadEndsWithItsRun(@TempDir Path dir) throws Exception {
        Scenario.of(KeepsGoing.class, "sleeping")
                .stepLimit(2_000)
                .snapshots(dir.resolve("threads.txt"), Duration.ofMinutes(10))
                .run(Oracle.usual());
        assertEquals(List.of(), left("determino-snapshots"));
    }

    /** The host's threads whose name starts so, once there are none or ten seconds have gone. */
    private static List<String> left(String prefix) throws InterruptedException {
        long start = System.nanoTime();
        while (true) {
            List<String> left = Thread.getAllStackTraces().keySet().stream()
                    .map(Thread::getName)
                    .filter(n -> n.startsWith(prefix))
                    .toList();
            if (left.isEmpty() || System.nanoTime() - start > 10_000_000_000L) {
                return left;
            }
            Thread.sleep(20);
        }
    }
}
