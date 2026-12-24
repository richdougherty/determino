package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.spin.ProgressLoops;
import examples.spin.StoreSpins;
import examples.spin.WaitShapes;
import java.util.Set;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A loop that stores what it reads to a local is still waiting if the local carries nothing over to the next turn
 * ({@code do { e = lvElement(buffer, offset); } while (e == null);}, JCTools' and Caffeine's MPSC poll): its back-edge
 * stands aside like a hinted spin's. And a loop that does get somewhere (a counter, an accumulator, a compare-and-set
 * that succeeds, an iterator) never stands aside, whatever it reads.
 */
class StoreSpinTest {
    private static final String[] SPINS = {"doWhile", "while", "helper", "varHandle", "unsafe", "atomicArray", "long", "derived", "caffeine", "tryTake"};
    private static final ModelSetup[] MODELS = {ModelSetup.of(MemoryModel.SEQUENTIAL), ModelSetup.of(MemoryModel.X86_64),
            ModelSetup.of(MemoryModel.ARM64), ModelSetup.of(MemoryModel.JMM), ModelSetup.typical(MemoryModel.X86_64), ModelSetup.typical(MemoryModel.ARM64)};

    private static Scenario spin(String how) {
        return Scenario.of(StoreSpins.class, "run", how).stepLimit(100_000);
    }

    private static Scenario progress(String how) {
        return Scenario.of(ProgressLoops.class, "run", how).stepLimit(100_000);
    }

    @Test
    void aSpinThatStoresWhatItReadsStandsAside() {
        for (String how : SPINS) {
            for (ModelSetup model : MODELS) {
                for (long seed = 0; seed < 4; seed++) {
                    Outcome o = model.apply(spin(how)).run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
                    assertEquals("x", o.label(), how + " " + model + " seed " + seed + ": " + o.kind());
                }
            }
        }
    }

    @Test
    void aSpinThatStoresWhatItReadsCanBeSearched() {
        for (String how : SPINS) {
            for (ModelSetup model : MODELS) {
                SearchResult r = model.apply(spin(how)).explore(2, Reduction.NEEDED_DEPARTURES, 2_000);
                assertEquals(Set.of("x"), r.outcomes().keySet(), how + " " + model);
                assertTrue(r.complete(), how + " " + model + ": " + r.runs() + " runs");
            }
        }
    }

    /**
     * The other ways of waiting with no hint that a search now gets through (each was a step limit): a yield that is
     * {@code sleep(0)}, a deadline on the clock, a back-off that stops growing, a count kept for its own sake, a local
     * carried round unchanged (JCTools' MpmcArrayQueue.poll), an exception for "not yet", and spins round calls that
     * have loops of their own inside (the JDK's Semaphore.tryAcquire, ConcurrentLinkedQueue.poll, a timed
     * CompletableFuture.get that times out at once).
     */
    @Test
    void otherWaysOfWaitingWithNoHintCanBeSearched() {
        for (String how : new String[] {"sleep0", "deadline", "growingBackoff", "spinCount", "carriedConstant", "exception", "nestedCall",
                "clqPoll", "tryAcquire", "futureGet"}) {
            Scenario s = Scenario.of(WaitShapes.class, "run", how).stepLimit(100_000);
            if (how.equals("clqPoll") || how.equals("tryAcquire") || how.equals("futureGet")) {
                s = s.treat(Treatment.UNDER_TEST, JdkGroups.CONCURRENCY);
            }
            for (MemoryModel model : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.X86_64}) {
                SearchResult r = s.memoryModel(model).explore(2, Reduction.NEEDED_DEPARTURES, 1_000);
                assertEquals(Set.of("x"), r.outcomes().keySet(), how + " " + model);
                assertTrue(r.complete(), how + " " + model + ": " + r.runs() + " runs");
            }
        }
    }

    private static final String[][] PROGRESS = {{"counter", "3000"}, {"accumulator", "3000"}, {"countdown", "-1"},
            {"boundedSpin", "3000"}, {"casRetry", "3000"}, {"casNoLocals", "3000"}, {"listWalk", "3000"}, {"cursor", "3000"},
            {"heapCounter", "3000"}, {"jdkIterator", "3000"}, {"nested", "3000"}, {"callsSpin", "3000"},
            {"callsCarryingSpin", "3000"}, {"readsOnlyCallsSpin", "3000"}};

    /** Standing aside would let the clock move (each turn of spinning takes a microsecond) and cost a step a turn. */
    @Test
    void aLoopThatGetsSomewhereNeverStandsAside() {
        for (String[] c : PROGRESS) {
            for (ModelSetup model : MODELS) {
                for (long seed = 0; seed < 3; seed++) {
                    Outcome o = model.apply(progress(c[0]))
                            .run(seed == 0 ? Oracle.usual() : Oracle.random(seed, 0.3));
                    String what = c[0] + " " + model + " seed " + seed;
                    assertEquals(c[1], o.label(), what + ": " + o.kind());
                    assertEquals(0, o.virtualNanos(), what + ": time passed, so the loop stood aside");
                }
            }
        }
    }

    /**
     * java.util inside, a loop over a list's iterator calls the iterator's copy, not stepped inside, through the helper that
     * judges the call by its receiver: unseen code whose state moves on, so the loop is working, as it is with the
     * iterator outside (LoopHooks looks through the helper).
     */
    @Test
    void aLoopOverAnIteratorInsideIsWorking() {
        Outcome o = progress("jdkIterator").run(Oracle.usual());
        assertEquals("3000", o.label(), o.toString());
        assertEquals(0, o.virtualNanos(), "time passed, so the loop stood aside");
    }

    @Test
    void aLoopThatGetsSomewhereIsSearchedToItsEnd() {
        for (String[] c : PROGRESS) {
            SearchResult r = progress(c[0]).explore(2, Reduction.NEEDED_DEPARTURES, 2_000);
            assertEquals(Set.of(c[1]), r.outcomes().keySet(), c[0]);
        }
    }
}
