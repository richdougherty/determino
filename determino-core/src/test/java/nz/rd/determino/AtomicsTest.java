package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.AtomicModes;
import examples.Tlr;
import examples.atomic.Adders;
import examples.atomic.Functional;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@code java.util.concurrent.atomic} with real access modes, under the JMM unless a row says otherwise. Left outside,
 * the atomics' hooks cover few methods and make each volatile, and the rest are the JDK policy's fences; rows that
 * fail that way also run with the atomics inside ({@code ...WithTheAtomicsInside}). A weak CAS fails for no reason
 * only under {@code spuriousCasFailures}.
 */
class AtomicsTest {
    private static final int SEEDS = 40;

    /** As {@link LibRuns#outcomes}: a PRUNED run (a promise load buffering made and no thread kept) is no outcome. */
    private static Set<String> outcomes(Scenario s, int seeds) {
        return LibRuns.outcomes(s, seeds);
    }

    private static Scenario jmm(Class<?> c, String method, Object... args) {
        return Scenario.of(c, method, args).memoryModel(MemoryModel.JMM);
    }

    /** As {@link #jmm}, with the JDK's atomics inside: their own code, its VarHandle and Unsafe accesses modelled. */
    private static Scenario inside(Class<?> c, String method, Object... args) {
        return jmm(c, method, args).treat(Treatment.UNDER_TEST, "java.util.concurrent.atomic.*");
    }

    /** A run whose label passes {@code wanted}, among {@code seeds} runs, its schedule replaying; or null. */
    private static Outcome find(Scenario s, int seeds, Predicate<String> wanted, java.util.function.LongFunction<Oracle> oracle) {
        for (int seed = 0; seed < seeds; seed++) {
            Outcome o = s.run(oracle.apply(seed));
            if (wanted.test(o.label())) {
                assertEquals(o.label(), s.replay(o.schedule()).label(), "its schedule replays");
                return o;
            }
        }
        return null;
    }

    private static Outcome find(Scenario s, int seeds, Predicate<String> wanted) {
        return find(s, seeds, wanted, seed -> Oracle.random(seed, 0.3));
    }

    /**
     * {@code publish}'s writer makes one weak CAS, with no retry: failed spuriously (2026-12-typical's spuriousCasFailures),
     * the flag is never set and the reader spins to a step limit. These rows are about what a mode publishes, so
     * they leave that out; {@link #weakCompareAndSetNeverFailsSpuriouslyUnasked} has it.
     */
    private static Scenario publish(Scenario s) {
        return s.spuriousCasFailures(false);
    }

    private static final String[][] PUBLISHING = {{"set", "get"}, {"lazySet", "getAcquire"}, {"setRelease", "get"}, {"set", "getAcquire"},
            {"getAndIncrement", "getAcquire"}, {"weakCompareAndSetRelease", "getAcquire"}, {"compareAndExchangeRelease", "getAcquire"}};
    /** A read-modify-write releases only in a mode that does: an acquire or plain one publishes nothing. */
    private static final String[][] NOT_PUBLISHING = {{"set", "getPlain"}, {"setPlain", "get"}, {"setOpaque", "getOpaque"}, {"lazySet", "getOpaque"},
            {"weakCompareAndSetPlain", "getAcquire"}, {"compareAndExchangeAcquire", "getAcquire"}};

    @Test
    void releaseAndAcquireOrStrongerPublish() {
        for (String[] modes : PUBLISHING) {
            assertEquals(Set.of("42"), outcomes(publish(jmm(AtomicModes.class, "publish", modes[0], modes[1])), SEEDS), String.join("/", modes));
        }
    }

    @Test
    void releaseAndAcquireOrStrongerPublishWithTheAtomicsInside() {
        for (String[] modes : PUBLISHING) {
            assertEquals(Set.of("42"), outcomes(publish(inside(AtomicModes.class, "publish", modes[0], modes[1])), SEEDS), String.join("/", modes));
        }
    }

    @Test
    void plainAndOpaqueDoNotPublish() {
        for (String[] modes : NOT_PUBLISHING) {
            assertEquals(Set.of("0", "42"), outcomes(publish(jmm(AtomicModes.class, "publish", modes[0], modes[1])), SEEDS), String.join("/", modes));
        }
    }

    @Test
    void plainAndOpaqueDoNotPublishWithTheAtomicsInside() {
        for (String[] modes : NOT_PUBLISHING) {
            assertEquals(Set.of("0", "42"), outcomes(publish(inside(AtomicModes.class, "publish", modes[0], modes[1])), SEEDS), String.join("/", modes));
        }
    }

    @Test
    void aPlainReadModifyWriteContinuesTheReleaseSequence() {
        assertEquals(Set.of("42"), outcomes(jmm(AtomicModes.class, "releaseSequence"), SEEDS));
    }

    @Test
    void fieldUpdatersShareTheFieldsLocation() {
        assertEquals(Set.of("42"), outcomes(jmm(AtomicModes.class, "updaterAndField"), SEEDS));
    }

    @Test
    void fieldUpdatersShareTheFieldsLocationWithTheAtomicsInside() {
        assertEquals(Set.of("42"), outcomes(inside(AtomicModes.class, "updaterAndField"), SEEDS));
    }

    @Test
    void readModifyWritesNeverLoseUpdates() {
        assertEquals(Set.of("40"), outcomes(jmm(AtomicModes.class, "counter"), SEEDS));
    }

    // ---- atomic arrays: each element its own location, with each operation's own mode ----

    @Test
    void atomicArrayReleaseAndAcquirePublish() {
        for (String[] modes : new String[][] {{"set", "get"}, {"setRelease", "getAcquire"}, {"lazySet", "get"}}) {
            assertEquals(Set.of("42"), outcomes(jmm(Adders.class, "arrayPublish", modes[0], modes[1]), SEEDS), String.join("/", modes));
        }
    }

    @Test
    void atomicArrayPlainAndOpaqueDoNotPublish() {
        for (String[] modes : new String[][] {{"set", "getPlain"}, {"setPlain", "get"}, {"setOpaque", "getOpaque"}}) {
            assertNotNull(find(jmm(Adders.class, "arrayPublish", modes[0], modes[1]), 200, "0"::equals), String.join("/", modes));
            assertNotNull(find(inside(Adders.class, "arrayPublish", modes[0], modes[1]), 200, "0"::equals), String.join("/", modes) + " inside");
        }
    }

    @Test
    void atomicArrayReadModifyWritesNeverLoseUpdates() {
        assertEquals(Set.of("[3, 3, 6]"), outcomes(jmm(Adders.class, "arrayCounter"), SEEDS));
        assertEquals(Set.of("42"), outcomes(jmm(Adders.class, "referencePublish"), SEEDS));
    }

    @Test
    void functionalUpdatesRetryAndLoseNothing() {
        assertEquals(Set.of("6 60 6 [0, 12] 6 true"), outcomes(jmm(Functional.class, "counters"), SEEDS));
    }

    @Test
    @Tag("reproducer")
    void whatAnUpdatesFunctionThrowsIsWhatTheProgramCatches() {
        assertEquals("mine anull", Scenario.of(examples.atomic.Throwing.class, "throwsAndNull").run(Oracle.usual()).label());
    }

    @Test
    void aFunctionalUpdatesCasIsAStepOfItsOwn() {
        assertEquals(Set.of("old", "new"), outcomes(jmm(Functional.class, "sideEffectBeforeCas"), SEEDS));
    }

    @Test
    void aFunctionalUpdatesCasIsAStepOfItsOwnWithTheAtomicsInside() {
        assertEquals(Set.of("old", "new"), outcomes(inside(Functional.class, "sideEffectBeforeCas"), SEEDS));
    }

    @Test
    void atomicArraySubclassFieldsAreNotElements() {
        Scenario s = Scenario.of(Adders.class, "arraySubclassFields");
        assertEquals(Set.of("[46, 11, 12, 13] p=4 c=4"), outcomes(s.memoryModel(MemoryModel.X86_64), 5), "TSO");
        assertEquals(Set.of("[46, 11, 12, 13] p=4 c=4"), outcomes(s.memoryModel(MemoryModel.ARM64), 5), "ARM");
    }

    @Test
    void aWriteMadeLongAgoIsVisible() {
        for (String mode : new String[] {"increment", "lazySet", "plain"}) {
            Scenario s = Scenario.of(Adders.class, "visibleAfterSleep", mode);
            assertEquals(Set.of("1"), outcomes(s.memoryModel(MemoryModel.X86_64), 100), "TSO/" + mode);
            if (!mode.equals("increment")) {
                assertEquals(Set.of("1"), outcomes(s.memoryModel(MemoryModel.ARM64), 100), "ARM/" + mode);
            }
        }
    }

    @Test
    void anIncrementMadeLongAgoIsVisibleOnArm() {
        assertEquals(Set.of("1"), outcomes(Scenario.of(Adders.class, "visibleAfterSleep", "increment").memoryModel(MemoryModel.ARM64), 100));
    }

    // ---- weak compare-and-set ----

    @Test
    void weakCompareAndSetNeverFailsSpuriouslyUnasked() {
        // Under 2026-12-minimal: 2026-12-typical asks for spuriousCasFailures (a weak CAS is one LL/SC attempt on ARM).
        assertEquals(Set.of("winners=1"), outcomes(jmm(Adders.class, "weakClaim").edition(Edition.E2026_12_MINIMAL), SEEDS));
        // Asked for, a weak CAS without a retry loop can lose every time.
        assertNotNull(find(jmm(Adders.class, "weakClaim").spuriousCasFailures(), 100, "winners=0"::equals), "weak CAS without a retry loop");
    }

    // ---- LongAdder and ThreadLocalRandom, as surrogates ----

    @Test
    void aSurrogateLongAdderCountsExactly() {
        assertEquals(Set.of("sum=9"), outcomes(inside(Adders.class, "adderCount"), SEEDS));
    }

    @Test
    void aSurrogateFieldUpdaterKnowsItsCaller() {
        assertEquals(Set.of("wins=1 set=true"), outcomes(inside(Adders.class, "fieldUpdater"), SEEDS));
    }

    @Test
    void aLongAddersSumIsNotASnapshot() {
        // Four departures, and no fewer: t1 goes first and is stopped having seen no cells; t2 goes, and its
        // compare-and-set on the base fails spuriously, so it makes the cells; main reads the base and is stopped
        // before the cells; t1 adds to the base main has read, and its decrement lands in a cell main has yet to.
        // Random and PCT schedules of a few hundred runs don't hit it; a search within four departures does
        // (about 12,000 runs), and within three finds nothing: it is depth, not something the reduction drops.
        Scenario s = inside(Adders.class, "adderSnapshot").spuriousCasFailures();
        assertEquals(Set.of("ok"), s.explore(3, Reduction.NEEDED_DEPARTURES).outcomes().keySet());
        // Within four the search stops at the first run that gives it.
        SearchResult four = s.search().bound(4).until(o -> o.label().equals("impossible sum -1")).run();
        nz.rd.determino.run.Schedule found = four.schedules().get("impossible sum -1");
        assertNotNull(found, four.summary());
        assertEquals(4, found.departures().size());
        assertEquals("impossible sum -1", s.replay(found).label());
    }

    @Test
    void threadLocalRandomIsPerThreadAndReplays() {
        Scenario s = jmm(Tlr.class, "draws");
        String first = s.run(Oracle.random(0, 0.3)).label();
        assertTrue(first.matches("\\d+ \\d+"), first);
        assertEquals(first, s.run(Oracle.random(0, 0.3)).label());
    }

    /** {@code Unsafe}'s fills, and its accesses of addresses, are steps like its other accesses. */
    @Test
    @Tag("reproducer")
    void anUnsafesFillsAndAddressesAreSteps() {
        for (String method : List.of("array", "offHeap", "address")) {
            assertEquals(
                    Set.of("0 then 1", "1 then 1"),
                    Scenario.of(examples.atomic.Filled.class, method)
                            .explore(1, Reduction.NEEDED_DEPARTURES)
                            .outcomes()
                            .keySet(),
                    method);
        }
    }

    /** What the host JVM last left in memory it gives the program would differ from run to run. */
    @Test
    @Tag("reproducer")
    void newOffHeapMemoryIsClean() {
        assertEquals("true", Scenario.of(examples.atomic.Filled.class, "clean").run(Oracle.usual()).label());
    }
}
