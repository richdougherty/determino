package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.jdk.BareWaits;
import java.util.Set;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A loop that asks a lock or a collection of {@code java.util.concurrent}'s again and again, with no hint, is seen to wait.
 * It was taken for work, as those calls may change anything: a run where one waited took a million steps, and was made again
 * with the loop a spin, as its label said.
 */
@Tag("reproducer")
class BareWaitsTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "tryLock", "tryAcquire", "poll", "pollFirst", "isEmpty", "containsKey", "getCount", "isDone", "sum", "two queues"
    })
    void aLoopThatOnlyAsksIsSeenToWait(String how) {
        for (Edition edition : new Edition[] {Edition.E2026_12_TYPICAL, Edition.E2026_12_MAXIMAL}) {
            if (how.equals("pollFirst") && edition == Edition.E2026_12_MAXIMAL) {
                continue; // A known gap: stepped inside, ConcurrentLinkedDeque.first's loop counts as work, to the step limit.
            }
            SearchResult r =
                    Scenario.of(BareWaits.class, "run", how).edition(edition).search().bound(1).run();
            assertEquals(Set.of("1"), r.outcomes().keySet(), edition::toString);
            assertTrue(r.complete());
        }
    }

    @Test
    void aLoopThatTakesSomethingEachTurnWorks() {
        SearchResult r = Scenario.of(BareWaits.class, "works").search().bound(1).maxRuns(20).run();
        assertEquals(Set.of("200"), r.outcomes().keySet());
    }
}
