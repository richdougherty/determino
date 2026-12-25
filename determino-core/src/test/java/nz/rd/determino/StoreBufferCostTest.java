package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * A thread's TSO store buffer can grow to thousands of stores when a search holds it back while the thread spins. A
 * read, or a new store, must not cost a walk of the whole buffer: a read of a field the thread has no store to in its
 * buffer skips it, and a store's place is found by iterator, not by index into the linked list. Before, the loop
 * corpus's {@code nestedInnerRuled} under TSO took about 2 s a run (20,000 steps), against 2 ms under SC.
 */
class StoreBufferCostTest {
    @Test
    void aLongBufferDoesNotMakeEachStepWalkIt() {
        LoopCorpus.Shape shape = LoopCorpus.SHAPES.stream().filter(s -> s.name().equals("nestedInnerRuled")).findFirst().orElseThrow();
        for (ModelSetup model : new ModelSetup[] {ModelSetup.of(MemoryModel.X86_64), ModelSetup.typical(MemoryModel.X86_64)}) {
            Scenario s = model.apply(shape.scenario());
            s.explore(1, Reduction.NEEDED_DEPARTURES, 20); // Untimed: nearly all of a first search is the JVM warming up.
            long start = System.nanoTime();
            SearchResult r = s.explore(1, Reduction.NEEDED_DEPARTURES, 20);
            long ms = (System.nanoTime() - start) / 1_000_000;
            System.out.println("StoreBufferCostTest " + model + ": " + r.runs() + " runs in " + ms + " ms");
            assertTrue(r.runs() == 20, model + ": " + r.runs() + " runs");
            assertTrue(ms < BOUND_MS, model + ": " + r.runs() + " runs took " + ms + " ms");
        }
    }

    /**
     * Nor does a method's end, where the thread's stores to arrays leave the buffer if the JDK called the method: each looked
     * through the whole buffer for one, and a recursion 80,000 deep that stores at every level took so long to come back that
     * the run was given up.
     */
    @Test
    void aLongBufferDoesNotMakeEachMethodsEndWalkIt() {
        Scenario s = Scenario.of(examples.threads.DeepRecursion.class, "withAFieldAndAStackOfItsOwn", 80_000)
                .memoryModel(MemoryModel.X86_64)
                .stepLimit(1_000_000);
        long start = System.nanoTime();
        assertEquals("80000", s.run(nz.rd.determino.run.Oracle.random(7, 0.1)).label());
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("StoreBufferCostTest deep: " + ms + " ms");
        assertTrue(ms < 3 * BOUND_MS, ms + " ms");
    }

    /** Many times the cost with the fix (half a second here, warm), half the cost without it (14 to 15 s). */
    static final long BOUND_MS = 8_000;
}
