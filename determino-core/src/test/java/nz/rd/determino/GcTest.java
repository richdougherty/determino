package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.gc.Orders;
import examples.gc.References;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The run's own references, collections at {@code System.gc()} and (with a probability) at allocations as choices of
 * the schedule, the Reference Handler and cleaners as threads of the run. Without {@code preciseGc()} the host's
 * collector decides what has died, through probes, so the scenarios drop objects by returning from a helper's frame
 * and not by a {@code = null} store.
 */
@Tag("reproducer")
class GcTest {
    private static String once(String method, Object... args) {
        return Scenario.of(References.class, method, args).run(Oracle.usual()).label();
    }

    private static String gc(String method, Object... args) {
        return Scenario.of(References.class, method, args).gc(0).run(Oracle.usual()).label();
    }

    @Test
    void withoutGarbageCollectionNothingIsEverCleared() {
        assertEquals("kept", once("dropped"));
        assertEquals("never cleaned", once("cleaned", "OK"));
    }

    @Test
    void aCollectionClearsWhatIsUnreachableAndNothingElse() {
        assertEquals("cleared", gc("dropped"));
        assertEquals("kept", gc("reachable"));
        assertEquals("kept", gc("soft"));
        assertEquals("outer cleared, inner cleared", gc("chain"));
        assertEquals("kept", once("reachable"));
        assertEquals("kept", once("soft"));
    }

    @Test
    void clearedReferencesAreEnqueuedByTheReferenceHandler() {
        assertEquals("both enqueued", gc("queued"));
    }

    @Test
    void cleanersRunOnlyForObjectsThatBecomeUnreachable() {
        assertEquals("cleaned", gc("cleaned", "OK"));
        assertEquals("never cleaned", gc("cleaned", "CAPTURES_SELF"));
    }

    @Test
    void aWeakCacheLosesAnEntryNobodyHolds() {
        Scenario bug = Scenario.of(References.class, "cache", "BUG").gc(0.05);
        Outcome found = null;
        for (int seed = 0; seed < 300 && found == null; seed++) {
            Outcome o = bug.run(Oracle.random(seed, 0.3));
            found = o.label().equals("entry vanished") ? o : null;
        }
        assertNotNull(found, "never found in 300 runs");
        assertEquals("entry vanished", bug.replay(found.schedule()).label(), "its schedule replays");
        Scenario fixed = Scenario.of(References.class, "cache", "FIXED").gc(0.05);
        for (int seed = 0; seed < 40; seed++) {
            assertEquals("hit", fixed.run(Oracle.random(seed, 0.3)).label(), "seed " + seed);
        }
    }

    /** A collection and a get are steps on what references refer to, so that a search tries the two in either order. */
    @Test
    void aSearchFindsAReferenceClearedAndNot() {
        Scenario s = Scenario.of(References.class, "askedAsItGoes").gc(0).preciseGc();
        for (Reduction r : new Reduction[] {Reduction.NONE, Reduction.NEEDED_DEPARTURES}) {
            assertEquals(
                    java.util.Set.of("cleared", "there"), s.search().bound(1).reduction(r).run().outcomes().keySet(), r.toString());
        }
    }

    /** What {@code Orders} finds within one departure. */
    private static java.util.Set<String> orders(MemoryModel model, String method, Object... args) {
        SearchResult found = search(Reduction.NEEDED_DEPARTURES, model, method, args);
        return found.outcomes().keySet();
    }

    private static SearchResult search(Reduction reduction, MemoryModel model, String method, Object... args) {
        return Scenario.of(Orders.class, method, args)
                .gc(0)
                .preciseGc()
                .memoryModel(model)
                .search()
                .bound(1)
                .maxRuns(2000)
                .reduction(reduction)
                .run();
    }

    /** A thread drops an object and says so by no step: the search that leaves out runs collects after it all the same. */
    @Test
    void aSearchCollectsBeforeAndAfterAThreadDropsAnObject() {
        for (String method : new String[] {"queued", "cleaned"}) {
            for (boolean fence : new boolean[] {true, false}) {
                assertEquals(
                        search(Reduction.NONE, MemoryModel.SEQUENTIAL, method, fence).outcomes().keySet(),
                        search(Reduction.NEEDED_DEPARTURES, MemoryModel.SEQUENTIAL, method, fence).outcomes().keySet(),
                        method + " " + fence);
            }
        }
    }

    /** {@code java.lang.ref}: what precedes a {@code reachabilityFence} happens before the reference is cleared, and enqueued. */
    @Test
    void whatPrecedesAReachabilityFenceIsSeenOnceTheReferenceIsEnqueued() {
        for (String method : new String[] {"queued", "cleaned"}) {
            assertEquals(java.util.Set.of("[used true]", "not yet"), orders(MemoryModel.SEQUENTIAL, method, true), method);
            var without = orders(MemoryModel.SEQUENTIAL, method, false);
            assertTrue(without.stream().anyMatch(o -> o.startsWith("CONCURRENT_USE")), () -> "no fence, no order: " + without);
        }
    }

    /** The Reference Handler threw a NullPointerException where it hadn't seen a reference's queue written. */
    @Test
    void whatPrecedesTheMakingOfAReferenceIsSeenOnceItIsEnqueued() {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.JMM, MemoryModel.ARM64}) {
            assertEquals(java.util.Set.of("1", "not yet"), orders(model, "registered"), model.toString());
        }
    }

    /** JLS 12.6: the end of an object's constructor happens before its finalizer starts. */
    @Test
    void aFinalizerSeesWhatTheConstructorMade() {
        for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.JMM, MemoryModel.ARM64}) {
            assertEquals(java.util.Set.of("[made, whole]", "not yet"), orders(model, "finalized"), model.toString());
        }
    }
}
