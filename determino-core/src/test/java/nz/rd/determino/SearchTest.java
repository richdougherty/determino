package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Progress;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** A search set up by {@link Scenario#search}: what it reports while it runs, what stops it, and how it sums up. */
class SearchTest {
    private static Scenario lostUpdate() {
        return Scenario.main(examples.LostUpdate.class).edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.SEQUENTIAL);
    }

    private static Scenario racyCounter() {
        return Scenario.main(examples.RacyCounter.class).edition(Edition.E2026_12_MINIMAL).memoryModel(MemoryModel.SEQUENTIAL);
    }

    @Test
    void aCompleteSearchSaysWhatItCovered() {
        SearchResult r = lostUpdate().search().bound(2).run();
        assertTrue(r.complete());
        assertEquals(List.of("2", "1"), List.copyOf(r.outcomes().keySet()));
        assertEquals(
                "Searched every schedule with at most 2 departures from the usual order: " + r.runs() + " runs"
                        + (r.pruned() > 0 ? " (" + r.pruned() + " pruned)" : "") + ", 2 outcomes.",
                r.summary());
    }

    /**
     * The count of pruned runs counts every run that ended {@code PRUNED}, a load-buffering promise not kept among
     * them, not only those the reduction abandoned as equivalent: the summary calls them pruned, as the guide does
     * (concepts.md, "Pruned runs"). With no reduction, every one is a promise not kept.
     */
    @Test
    void theSummaryCallsPrunedRunsPrunedWhateverPrunedThem() {
        SearchResult r = Scenario.of(examples.litmus.Litmus.class, "LB")
                .memoryModel(MemoryModel.ARM64)
                .loadBuffering(true)
                .explore(2, Reduction.NONE);
        assertTrue(r.pruned() > 0, r.summary());
        assertTrue(r.summary().contains(": " + r.runs() + " runs (" + r.pruned() + " pruned), "), r.summary());
    }

    /** The README's first search: it has to stay small, whatever the model. */
    @Test
    void theFirstExampleOfTheReadmeIsAFewDozenRunsUnderTheNewcomersDefault() {
        SearchResult r = Scenario.main(examples.LostUpdate.class)
                .edition(Edition.LATEST)
                .memoryModel(MemoryModel.X86_64)
                .search()
                .bound(2)
                .run();
        assertTrue(r.complete());
        assertTrue(r.outcomes().containsKey("1"), r.outcomes().keySet().toString());
        assertTrue(r.runs() < 200, r.summary());
    }

    @Test
    void aSearchStoppedByItsRunLimitSaysSoAndIsNotComplete() {
        SearchResult r = racyCounter().search().bound(2).maxRuns(50).run();
        assertFalse(r.complete());
        assertEquals(50, r.runs());
        assertTrue(r.summary().startsWith("Stopped at the limit of 50 runs before trying every schedule with at most 2"), r.summary());
        assertTrue(r.summary().endsWith("Runs not made may give other outcomes."), r.summary());
    }

    @Test
    void aSearchStoppedByItsTimeLimitSaysSoAndReportsProgressOnTheWay() {
        racyCounter().run(Oracle.usual()); // The first run rewrites the program: over a second on a busy machine.
        List<Progress> seen = new ArrayList<>();
        SearchResult r = racyCounter()
                .search()
                .bound(2)
                .maxTime(Duration.ofMillis(1500))
                .onProgress(Duration.ofMillis(50), seen::add)
                .run();
        assertFalse(r.complete());
        assertEquals("the time limit of 1500 ms", r.stopped());
        assertTrue(r.elapsed().toMillis() >= 1500 && r.elapsed().toMillis() < 20_000, r.elapsed().toString());
        assertTrue(seen.size() >= 2, seen.toString());
        assertTrue(seen.get(seen.size() - 1).runs() <= r.runs());
        assertTrue(seen.get(0).runs() < seen.get(seen.size() - 1).runs(), seen.toString());
    }
}
