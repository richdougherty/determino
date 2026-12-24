package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.threads.AsyncTasks;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The common pool of a run that says nothing of its processors has two workers, so that two of its tasks can race. */
@Tag("reproducer")
class AsyncTasksTest {
    @ParameterizedTest
    @ValueSource(strings = {"countedByTwo", "submittedCount"})
    void twoTasksOfTheCommonPoolCanRace(String program) {
        Set<String> seen = new TreeSet<>();
        Scenario.of(AsyncTasks.class, program).search().bound(1).run().outcomes().values().forEach(o -> seen.add(o.toString()));
        assertEquals(Set.of("FINISHED count=1", "FINISHED count=2"), seen);
    }

    @Test
    void aTaskThatWaitsForAnotherIsNotADeadlock() {
        Scenario s = Scenario.of(AsyncTasks.class, "oneWaitsForTheOther");
        assertEquals("FINISHED both", s.run(Oracle.usual()).toString());
        for (int seed = 0; seed < 20; seed++) {
            Outcome o = s.run(Oracle.random(seed, 0.1));
            assertEquals("FINISHED both", o.toString(), "seed " + seed);
        }
    }

    /** With two processors the pool has one worker, as on a JVM: a deadlock, which says why. */
    @Test
    void withTwoProcessorsItIsADeadlockThatSaysWhy() {
        Scenario s = Scenario.of(AsyncTasks.class, "oneSubmittedWaitsForTheOther");
        assertEquals("FINISHED both", s.run(Oracle.usual()).toString());
        Outcome o = s.processors(2).run(Oracle.usual());
        assertEquals(Outcome.Kind.DEADLOCK, o.kind(), o.toString());
        assertTrue(o.detail().contains("parked for CountDownLatch#1 (it is the common pool's only worker, with 2 processors: processors(3) gives it two)"), o.detail());
    }
}
