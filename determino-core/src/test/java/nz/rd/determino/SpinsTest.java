package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.spin.Retries;
import examples.spin.corpus.Corpus;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import nz.rd.determino.run.Spins;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Where a bounded search departs among a thread's repeated steps ({@link Spins}). */
class SpinsTest {
    private static SearchResult search(Class<?> c, String method, Spins spins, long stepLimit) {
        return Scenario.of(c, method)
                .stepLimit(stepLimit)
                .search()
                .bound(1)
                .reduction(Reduction.NEEDED_DEPARTURES)
                .spins(spins)
                .run();
    }

    private static Set<String> outcomes(SearchResult r) {
        return new TreeSet<>(r.outcomes().keySet());
    }

    /**
     * A loop that waits for another thread until the step limit (follow-up 11): under EVERY a run per repeat, so the
     * runs grow with the limit; sampled, a few, with the same outcomes.
     */
    @Test
    void aLoopWaitingUntilTheStepLimitIsSampled() {
        SearchResult every = search(Corpus.class, "lambdaCondition", Spins.EVERY, 1_000);
        SearchResult fib = search(Corpus.class, "lambdaCondition", Spins.FIBONACCI, 1_000);
        SearchResult fibLonger = search(Corpus.class, "lambdaCondition", Spins.FIBONACCI, 4_000);
        assertEquals(outcomes(every), outcomes(fib));
        assertTrue(every.runs() > 900, every.summary());
        assertTrue(fib.runs() < 40, fib.summary());
        assertTrue(fibLonger.runs() < fib.runs() + 10, "four times the limit adds a few runs: " + fibLonger.summary());
        assertEquals(0, every.spinsSkipped());
        assertTrue(fib.spinsSkipped() > 900);
        assertTrue(fib.summary().contains("left out (FIBONACCI)"), fib.summary());
    }

    /**
     * A search says when its runs end at the step limit, or come within half of it (follow-up 11): what a run would
     * do past the limit, it didn't see. A loop of 37 tries is far from it, and says nothing.
     */
    @Test
    void aSearchSaysWhenItsRunsReachTheStepLimit() {
        SearchResult strict = Scenario.of(Corpus.class, "lambdaCondition").stepLimit(1_000).strictStalls()
                .search().bound(1).run();
        assertEquals(2, strict.stepLimited(), strict.summary());
        assertEquals(1_000, strict.stepLimit());
        assertTrue(strict.summary().contains("2 runs ended at the step limit of 1000 steps"), strict.summary());
        SearchResult near = Scenario.of(Corpus.class, "lambdaCondition").stepLimit(1_000).search().bound(1).run();
        assertEquals(0, near.stepLimited(), "recovered: " + near.summary());
        assertTrue(near.mostSteps() >= 500, near.summary());
        assertTrue(near.summary().contains("of the 1000 steps a run may take"), near.summary());
        SearchResult far = search(Retries.class, "giveUp", Spins.FIBONACCI, 10_000);
        assertTrue(far.mostSteps() < 5_000, far.summary());
        assertEquals("", far.nearStepLimit());
    }

    /**
     * Where time may pass while a thread spins, the clock could go before each turn: a sleep of 100 ms is 4,000 turns, and
     * was as many runs. The turns are sampled, as the thread's own steps are, with every turn's outcomes.
     */
    @Test
    @Tag("reproducer")
    void aSpinWhileAnotherThreadSleepsIsSampled() {
        SearchResult every = stopFlag(50_000, Spins.EVERY);
        SearchResult fib = stopFlag(50_000, Spins.FIBONACCI);
        assertEquals(Set.of("after=0", "after=1"), outcomes(every));
        assertEquals(outcomes(every), outcomes(fib));
        assertTrue(every.runs() > 150, every.summary());
        assertTrue(fib.runs() < 80, fib.summary());
        SearchResult longer = stopFlag(100_000_000, Spins.FIBONACCI);
        assertEquals(outcomes(every), outcomes(longer));
        assertTrue(longer.runs() < 120, longer.summary());
    }

    private static SearchResult stopFlag(long nanos, Spins spins) {
        return Scenario.of(Retries.class, "stopFlag", nanos)
                .busyTime(true)
                .search()
                .bound(1)
                .reduction(Reduction.NEEDED_DEPARTURES)
                .spins(spins)
                .run();
    }

    /** Unless a search says, it samples (FIBONACCI); the suite can set another default to compare. */
    @Test
    void aSearchSamplesUnlessItSays() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("determino.internal.searchSpins") == null);
        SearchResult r = Scenario.of(Corpus.class, "lambdaCondition").stepLimit(1_000).search().bound(1).run();
        assertEquals(Spins.FIBONACCI, r.spins());
        assertTrue(r.runs() < 40, r.summary());
    }

    /** A limit on tries is found from both sides: the other thread getting in before it, and only after the loop. */
    @Test
    void aRetryLimitIsFoundFromBothSides() {
        for (Spins spins : Spins.values()) {
            SearchResult r = search(Retries.class, "giveUp", spins, 10_000);
            assertEquals(Set.of("ready", "gave up"), outcomes(r), spins + ": " + r.summary());
        }
    }

    /**
     * Accepted gap: an outcome of one exact count (30 tries: the other thread gets in at the 31st repeat; neither is
     * a Fibonacci number or a power of two) is found only when every repeat is tried. Sampling is for loops whose outcome depends on which side of a limit the count
     * is, not on the count itself; a test that needs the count sets EVERY.
     */
    @Test
    void anOutcomeOfOneExactCountNeedsEvery() {
        assertTrue(outcomes(search(Retries.class, "exactCount", Spins.EVERY, 10_000)).contains("thirty"));
        assertEquals(Set.of("other"), outcomes(search(Retries.class, "exactCount", Spins.FIBONACCI, 10_000)));
        assertEquals(Set.of("other"), outcomes(search(Retries.class, "exactCount", Spins.DOUBLING, 10_000)));
    }

    private static SearchResult notes(boolean two, Spins spins, Reduction reduction) {
        return Scenario.of(Retries.class, "notes", two).search().bound(1).reduction(reduction).spins(spins).run();
    }

    /**
     * An accepted gap: the fourth read in a row of one field is sampled out as a waiting loop's is, though the thread keeps
     * what each gave, so a search by default doesn't find the change just before it.
     */
    @Test
    void theFourthReadInARowOfOneFieldIsLeftOut() {
        SearchResult every = notes(false, Spins.EVERY, Reduction.NEEDED_DEPARTURES);
        SearchResult fib = notes(false, Spins.FIBONACCI, Reduction.NEEDED_DEPARTURES);
        assertEquals(Set.of("00000", "00001", "00011", "00111", "01111", "11111"), outcomes(every));
        assertEquals(Set.of("00000", "00001", "00111", "01111", "11111"), outcomes(fib));
        assertEquals(1, fib.spinsSkipped());
    }

    /**
     * An accepted gap: with another read in between, a run that leaves before that one ends the same, and a search with no
     * reduction makes it. NEEDED_DEPARTURES leaves it out in favour of the one that is sampled out, so neither is made. The checked
     * build ({@code -Pchecked}) reports that.
     */
    @Test
    void aRunIsLeftOutInFavourOfOneThatIsSampledOut() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("determino.internal.searchForesight") == null);
        String lost = "0000001010";
        assertTrue(outcomes(notes(true, Spins.EVERY, Reduction.NEEDED_DEPARTURES)).contains(lost));
        assertTrue(!outcomes(notes(true, Spins.FIBONACCI, Reduction.NEEDED_DEPARTURES)).contains(lost));
        assertTrue(outcomes(notes(true, Spins.FIBONACCI, Reduction.NONE)).contains(lost));
    }
}
