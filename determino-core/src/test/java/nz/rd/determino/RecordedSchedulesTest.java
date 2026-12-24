package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.Litmus;
import java.util.concurrent.atomic.AtomicInteger;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** A recorded schedule answers in one run; a missing or unfitting one falls back to the search, never to a wrong answer. */
class RecordedSchedulesTest {
    private static Scenario sb() {
        return Scenario.of(Litmus.class, "SB").edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.X86_64);
    }

    private static SearchResult search(String weak, AtomicInteger searches) {
        searches.incrementAndGet();
        return sb().search().bound(3).reduction(Reduction.NEEDED_DEPARTURES).maxRuns(50_000)
                .until(o -> o.label().equals(weak)).run();
    }

    /** Its searches are to be searches: recorded, they would no longer be. */
    @org.junit.jupiter.api.BeforeEach
    void notWhileRecording() {
        org.junit.jupiter.api.Assumptions.assumeFalse(RecordedSchedules.RECORD);
    }

    @Test
    void aRecordedScheduleReplaysWithoutSearching() {
        AtomicInteger searches = new AtomicInteger();
        assertTrue(RecordedSchedules.gives("litmus/SB@X86_64=0_0", sb(), o -> o.label().equals("0 0"), 3,
                () -> search("0 0", searches)));
        assertEquals("replayed", RecordedSchedules.lastHow);
        assertEquals(0, searches.get());
    }

    @Test
    void aScheduleThatNoLongerGivesTheOutcomeFallsBackToTheSearch() {
        // The recording gives 0 0, not 2 2: stale for this question, so the search answers: no run gives 2 2.
        AtomicInteger searches = new AtomicInteger();
        assertFalse(RecordedSchedules.gives("litmus/SB@X86_64=0_0", sb(), o -> o.label().equals("2 2"), 3,
                () -> search("2 2", searches)));
        assertEquals("stale, searched", RecordedSchedules.lastHow);
        assertEquals(1, searches.get());
    }

    @Test
    void aScheduleDeeperThanTheBoundFallsBackToTheSearch() {
        AtomicInteger searches = new AtomicInteger();
        assertTrue(RecordedSchedules.gives("litmus/SB@X86_64=0_0", sb(), o -> o.label().equals("0 0"), 0,
                () -> search("0 0", searches)));
        assertEquals("stale, searched", RecordedSchedules.lastHow);
        assertEquals(1, searches.get());
    }

    @Test
    void withNoRecordingItSearches() {
        AtomicInteger searches = new AtomicInteger();
        assertTrue(RecordedSchedules.gives("test/none", sb(), o -> o.label().equals("0 0"), 3,
                () -> search("0 0", searches)));
        assertEquals("searched", RecordedSchedules.lastHow);
        assertEquals(1, searches.get());
    }
}
