package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A call with a timeout works out when it gives up in the step that reads the time. Parking and the network's calls did so
 * before that step, by the time at the thread's step before: whether time passed ahead of that one changed the run, no step
 * said so, and a search left out runs that were like no other.
 */
@Tag("reproducer")
class TimedCallsSearchTest {
    @Test
    void timeThatPassesBeforeAParkIsTold() throws Exception {
        same(Scenario.of(Class.forName("examples.SmallProgram"), "run", "sl|pkT|!gs"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"park", "accept", "read", "receive", "connect", "select"})
    void nothingIsLostBesideATimedCall(String call) throws Exception {
        same(Scenario.of(Class.forName("examples.TimedCalls"), "overWhenSeen", call));
    }

    /** These read the time themselves, in a step, before they park: they were right all along. */
    @ParameterizedTest
    @ValueSource(strings = {"poll", "offer", "tryLock", "await", "get"})
    void norBesideOneThatReadsTheTimeItself(String call) throws Exception {
        same(Scenario.of(Class.forName("examples.TimedCalls"), "overWhenSeen", call));
    }

    /** As the last, by a scheduler's thread. A departure fewer: a pool's searches are longer. */
    @ParameterizedTest
    @ValueSource(strings = {"schedule", "orTimeout"})
    void norOfATaskThatIsDue(String how) throws Exception {
        same(Scenario.of(Class.forName("examples.TimedCalls"), "dueWhenSeen", how), 1);
    }

    private static void same(Scenario s) {
        same(s, 2);
    }

    private static void same(Scenario s, int bound) {
        s = s.memoryModel(MemoryModel.SEQUENTIAL);
        SearchResult all = s.search().bound(bound).reduction(Reduction.NONE).run();
        SearchResult some = s.search().bound(bound).run();
        assertTrue(all.complete() && some.complete());
        assertEquals(all.outcomes().keySet(), some.outcomes().keySet());
    }
}
