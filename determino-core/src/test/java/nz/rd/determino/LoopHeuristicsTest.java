package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.spin.LongWork;
import examples.spin.RuleSpins;
import examples.spin.corpus.Corpus;
import java.util.List;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.Schedule;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Counts in loops (a field, an element or an atomic stepped by a constant and read by nobody), work that propagates
 * out of an inner loop, aggressive detection, and the recovery of a run that stalls.
 */
class LoopHeuristicsTest {
    private static final String RULES = "examples.spin.RuleSpins";
    private static final String CORPUS = "examples.spin.corpus.Corpus";

    private static Scenario corpus(String method) {
        return Scenario.of(Corpus.class, method).stepLimit(100_000).strictStalls();
    }

    private static Scenario rule(String how) {
        return Scenario.of(RuleSpins.class, "run", how).stepLimit(100_000).strictStalls();
    }

    private static SearchResult search(Scenario s) {
        return s.explore(2, Reduction.NEEDED_DEPARTURES, 300);
    }

    // ---- counts ----

    @Test
    void aCountNobodyReadsIsNoChange() {
        for (String shape : new String[] {"fieldCounter", "staticCounter", "atomicStats", "atomicAdd", "arrayCounter", "atomicArrayCounter",
                "counterInCallee", "libraryRing", "spinInLambda"}) {
            Outcome o = corpus(shape).run(Oracle.usual());
            assertEquals("x", o.label(), shape);
            assertTrue(o.steps() < 1_000, shape + ": " + o.steps() + " steps");
            SearchResult r = search(corpus(shape));
            assertEquals(Set.of("x"), r.outcomes().keySet(), shape);
            assertTrue(r.complete(), shape);
            // With detection off, the same count is work: preempted only by fairness.
            if (!shape.equals("spinInLambda")) { // There the main thread lets the wait go before it starts.
                assertTrue(corpus(shape).spinHeuristic(false).run(Oracle.usual()).steps() > 20_000, shape);
            }
        }
    }

    @Test
    void aCountTheLoopReadsIsWorkEvenThroughAMethod() {
        Outcome o = rule("countedAndRead").run(Oracle.usual());
        assertEquals("x", o.label());
        assertTrue(o.steps() > 20_000, o.steps() + " steps");
        // And a count that bounds the loop: it gives up after 50 turns in the usual run.
        assertEquals("gave up", corpus("counterBoundsLoop").run(Oracle.usual()).label());
        assertEquals(Set.of("gave up", "x"), search(corpus("counterBoundsLoop")).outcomes().keySet());
    }

    @Test
    void aCountAnotherThreadHasReadIsAChangeAgain() {
        // The producer reads the count, then sleeps a millisecond. Unread, the count would let the main thread stand
        // aside, and time pass for it; read, it is work again: the clock never moves while it can step, so the run
        // stalls, and is recovered by assuming the loop spins.
        Outcome o = rule("countSeen").stepLimit(5_000).run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        assertTrue(o.stall().contains("working: its last turn changed something"), o.stall());
        assertEquals("x [assumed spin: " + RULES + "#run[4]]", Scenario.of(RuleSpins.class, "run", "countSeen").stepLimit(15_000).run(Oracle.usual()).label());
        // Every value the reader can see within the bound, as with detection off.
        // Both values the reader can see. Once it has read, the count is work, and a schedule that never runs the
        // reader again stalls (the search has no fairness); recovery finishes those runs.
        SearchResult r = search(corpus("counterSeenByOther"));
        assertTrue(r.outcomes().keySet().containsAll(Set.of("x 0", "x >0")), r.outcomes().keySet().toString());
        assertTrue(Set.of("x 0", "x >0", "STEP_LIMIT ").containsAll(r.outcomes().keySet()), r.outcomes().keySet().toString());
        assertEquals("x", corpus("counterBoundsOther").run(Oracle.usual()).label());
    }

    @Test
    void aCountReadAfterTheLoopKeepsBothOutcomes() {
        assertEquals(Set.of("x none", "x spun"), search(corpus("counterReadAfter")).outcomes().keySet());
    }

    // ---- work inside ----

    @Test
    void aWorkingRuleOnAnInnerLoopMakesTheOuterTurnWork() {
        assertTrue(corpus("nestedLocalInner").run(Oracle.usual()).steps() < 1_000);
        Scenario ruled = corpus("nestedInnerRuled").workingLoop(CORPUS + "#nestedInnerRuled[2]");
        Outcome o = ruled.stepLimit(5_000).run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        assertTrue(o.stall().contains("a loop inside it worked this turn"), o.stall());
        assertTrue(o.stall().contains("spinLoop(\"" + CORPUS + "#nestedInnerRuled[1]\")"), o.stall()); // The outer, not the ruled inner loop.
        assertFalse(o.stall().contains("spinLoop(\"" + CORPUS + "#nestedInnerRuled[2]\")"), o.stall());
        // A rule on the outer loop still wins for it.
        assertEquals("x", ruled.spinLoop(CORPUS + "#nestedInnerRuled[1]").run(Oracle.usual()).label());
    }

    // ---- aggressive ----

    @Test
    void aggressiveDetectionTakesUnseenWritesForNoChange() {
        assertTrue(rule("hashing").run(Oracle.usual()).steps() > 20_000);
        Outcome o = rule("hashing").aggressiveSpins("examples.spin.*").run(Oracle.usual());
        assertEquals("x", o.label());
        assertTrue(o.steps() < 1_000, o.steps() + " steps");
        assertEquals(Set.of("x"), search(rule("hashing").aggressiveSpins(RULES + "#*")).outcomes().keySet());
        // A working rule that names the loop wins.
        assertTrue(rule("hashing").aggressiveSpins("examples.spin.*").workingLoop(RULES + "#run[2]").run(Oracle.usual()).steps() > 20_000);
        // Only in the classes it names.
        assertTrue(rule("hashing").aggressiveSpins("examples.spin.corpus.*").run(Oracle.usual()).steps() > 20_000);
    }

    @Test
    void aggressiveDetectionCountsWritesAnotherThreadReads() {
        // The observer reads the flag the loop flips: its writes are seen, so the loop is work.
        Outcome o = corpus("toggleObserved").aggressiveSpins("examples.spin.corpus.*").run(Oracle.usual());
        assertEquals("x", o.label());
        assertTrue(o.steps() > 20_000, o.steps() + " steps");
    }

    /** The cost of aggressive detection: a loop that gets somewhere on its own stands aside, and time passes for it. */
    @Test
    void aggressiveDetectionCanMakeATimeoutFireThatNeverWould() {
        assertEquals("3", corpus("everyNth").run(Oracle.usual()).label());
        assertEquals("3 late", corpus("everyNth").aggressiveSpins("examples.spin.corpus.*").run(Oracle.usual()).label());
    }

    // ---- stall recovery ----

    @Test
    void aStallIsRecoveredByAssumingTheLoopSpins() {
        Scenario s = Scenario.of(RuleSpins.class, "run", "hashing").stepLimit(5_000); // Under 20,000: no preemption for fairness first.
        Outcome o = s.run(Oracle.usual());
        assertEquals("x [assumed spin: " + RULES + "#run[2]]", o.label());
        assertEquals(List.of(RULES + "#run[2]"), o.assumed());
        assertEquals(Outcome.Kind.FINISHED, o.kind());
        // Its schedule says what it assumed, and replays it.
        assertEquals(List.of(RULES + "#run[2]"), o.schedule().assumed());
        assertTrue(o.schedule().text().contains("assume spin " + RULES + "#run[2]"), o.schedule().text());
        assertEquals(o.schedule(), Schedule.parse(o.schedule().text()));
        assertEquals(o.label(), s.replay(Schedule.parse(o.schedule().text())).label());
        // Strict: the stall, as it was.
        assertEquals(Outcome.Kind.STEP_LIMIT, s.strictStalls().stepLimit(5_000).run(Oracle.usual()).kind());
    }

    @Test
    void aSearchRecordsRecoveredRunsUnderTheirOwnLabels() {
        Scenario s = Scenario.of(RuleSpins.class, "run", "hashing").stepLimit(5_000);
        SearchResult r = search(s);
        assertEquals(Set.of("x", "x [assumed spin: " + RULES + "#run[2]]"), r.outcomes().keySet());
        assertTrue(r.recovered() > 0);
        assertTrue(r.recoveryRuns() >= r.recovered());
        SearchResult strict = search(s.strictStalls());
        assertEquals(Set.of("STEP_LIMIT ", "x"), strict.outcomes().keySet());
        assertEquals(0, strict.recovered());
        // The search makes the same runs either way: recovery changes what a stalled run reports, not the search.
        assertEquals(strict.runs(), r.runs());
        for (Schedule schedule : r.schedules().values()) {
            Outcome replayed = s.replay(schedule);
            assertTrue(r.outcomes().containsKey(replayed.label()), replayed.label());
        }
    }

    @Test
    void aStallNoAssumptionGetsPastStaysAndSaysWhatWasTried() {
        Outcome o = Scenario.of(RuleSpins.class, "run", "forever").stepLimit(5_000).run(Oracle.usual());
        assertEquals(Outcome.Kind.STEP_LIMIT, o.kind());
        assertTrue(o.assumed().isEmpty());
        assertNotNull(o.stall());
        assertTrue(o.stall().contains("Stall recovery replayed this run assuming spinLoop(\"" + RULES + "#run[5]\")"), o.stall());
    }

    /**
     * Accepted for now: a run that is only long, and reaches the step limit at work, is replayed once for each loop it was
     * in, to the limit again each time, as recovery can't tell it from a stall. {@code strictStalls} makes it once.
     */
    @Test
    @Tag("reproducer")
    void aRunThatIsOnlyLongIsReplayedForEachLoopItWasIn() {
        Scenario s = Scenario.of(LongWork.class, "run", 1_000).stepLimit(2_000);
        SearchResult r = s.search().bound(0).run();
        assertEquals(Set.of("STEP_LIMIT "), r.outcomes().keySet());
        assertEquals(1, r.runs());
        assertEquals(3, r.recoveryRuns());
        assertEquals(0, s.strictStalls().search().bound(0).run().recoveryRuns());
    }
}
