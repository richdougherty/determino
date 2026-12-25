package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import examples.jdk.PoolWork;
import java.util.Set;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** A search over work on a ForkJoinPool, the common one that parallel streams use or the program's own. */
@Tag("reproducer")
class PoolWorkTest {
    /**
     * A worker that sees a task whose taker is held back goes idle and wakes itself until the taker goes on
     * ({@code LoopRules.KNOWN_SPINS}). It never stood aside, so such a run went to its step limit: a million steps, two
     * seconds, and a STEP_LIMIT that the program didn't earn.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "parallelStream|6", "parallelArray|[0, 1, 2, 3]", "forkAndJoin|2", "ownPool|2",
    })
    void aWorkerWaitsForATaskToBeTaken(String program, String result) {
        for (Edition edition : new Edition[] {Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL}) {
            SearchResult r = Scenario.of(PoolWork.class, program).edition(edition).search().bound(1).maxRuns(200).run();
            assertEquals(Set.of(result), r.outcomes().keySet(), edition + ", " + r.summary());
            for (Outcome o : r.outcomes().values()) {
                assertTrue(o.steps() < 5_000, () -> edition + ": " + o.steps() + " steps");
            }
        }
    }

    /**
     * A thread that waits for a parallel computation sees a task of it that nobody takes, and looks again and again
     * ({@code helpComplete}). It takes two departures to hold the task back so.
     */
    @org.junit.jupiter.api.Test
    void aThreadThatHelpsWaitsForATaskToBeTaken() {
        SearchResult r = Scenario.of(PoolWork.class, "parallelStream").stepLimit(20_000).search().bound(2).maxRuns(1_000).run();
        assertEquals(Set.of("6"), r.outcomes().keySet(), r.summary());
        for (Outcome o : r.outcomes().values()) {
            assertTrue(o.steps() < 5_000, () -> o.steps() + " steps");
        }
    }

    /**
     * A worker that joins a task another took looks for one of the other's to help with ({@code helpJoin}), and sees a slot
     * that the other has yet to fill, again and again. Held back there, the other never went on, and the run had no end.
     */
    @org.junit.jupiter.api.Test
    void aWorkerThatJoinsWaitsForATaskToBePushed() {
        // The steps of JDK 21's pool: on another the same two departures come elsewhere, or not at all.
        assumeTrue(Runtime.version().feature() == 21);
        Outcome o = Scenario.of(PoolWork.class, "sumOfFive")
                .memoryModel(MemoryModel.SEQUENTIAL)
                .stepLimit(5_000)
                .replay(Schedule.parse("determino schedule 1\nt.0#80 -> t.0.0\nt.0.0#53 -> t.0\n"));
        assertEquals("10", o.label());
    }
}
