package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.ArrayIndexes;
import java.util.List;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** An array's element is read after what gave its index: on every CPU, and whatever the JIT compiler does. */
@Tag("reproducer")
class ArrayIndexTest {
    private static final List<MemoryModel> MODELS =
            List.of(MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.ARM32, MemoryModel.POWER, MemoryModel.JMM);

    private static boolean stale(String program, MemoryModel model) {
        SearchResult r = Scenario.of(ArrayIndexes.class, program)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(model)
                .loadBuffering(model != MemoryModel.JMM) // See theJmmMayReadAnIndexBeforeItIsWritten.
                .explore(2, Reduction.NEEDED_DEPARTURES);
        assertTrue(r.complete(), r.summary());
        return r.outcomes().containsKey("1 0") || r.outcomes().containsKey("2 0");
    }

    @Test
    void anElementIsReadAfterItsIndex() {
        for (MemoryModel model : MODELS) {
            for (String program : List.of("index", "masked", "remainder", "floorMod", "element")) {
                assertEquals(false, stale(program, model), program + " under " + model);
            }
        }
    }

    /** Load buffering gives the reader an index that isn't written yet, which means that C2 put its load late. */
    @Test
    void anElementIsReadAfterAnIndexWhoseLoadIsLate() {
        for (Scenario late : List.of(
                Scenario.of(ArrayIndexes.class, "index"),
                Scenario.of(examples.litmus.LateIndex.class, "readTwice", 1))) {
            SearchResult r = late.edition(Edition.E2026_12_TYPICAL)
                    .memoryModel(MemoryModel.X86_64)
                    .explore(3, Reduction.NEEDED_DEPARTURES);
            assertTrue(r.complete(), r.summary());
            assertEquals(false, r.outcomes().containsKey("1 0"), r.summary());
        }
    }

    /** The volatile read may be early and the index late, and the element is after both. */
    @Test
    void anElementIsReadAfterALateIndexAndAnEarlyVolatile() {
        SearchResult r = Scenario.of(examples.litmus.LateIndex.class, "volatileBetween", 1)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64)
                .explore(3, Reduction.NEEDED_DEPARTURES);
        assertTrue(r.complete(), r.summary());
        assertEquals(
                java.util.Set.of("0 7 0", "0 7 1", "1 1 0", "1 1 1"),
                r.outcomes().keySet(),
                r.summary());
    }

    @Test
    void anElementThatIsReadWhateverTheIndexMayBeOld() {
        for (MemoryModel model : MODELS) {
            assertEquals(true, stale("unrelated", model), model.toString());
        }
    }

    /**
     * The JMM, with load buffering, lets the reader have the index before the writer has written it, and then the
     * element is old: no CPU does it, and the specification has nothing against it.
     */
    @Test
    void theJmmMayReadAnIndexBeforeItIsWritten() {
        SearchResult r = Scenario.of(ArrayIndexes.class, "index")
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.JMM)
                .explore(2, Reduction.NEEDED_DEPARTURES);
        assertTrue(r.outcomes().containsKey("1 0"), r.summary());
    }

    /**
     * A gap, accepted: a loop's element is read after the indexes of every earlier round too, so an old value that a
     * CPU may give there isn't found. Forgetting earlier rounds could give one that no CPU does, where a frame still
     * holds an earlier round's index.
     */
    @Test
    void anElementInALoopIsReadAfterEarlierRoundsIndexesToo() {
        assertEquals(true, stale("unrolled", MemoryModel.ARM64));
        assertEquals(false, stale("loop", MemoryModel.ARM64));
    }

    /**
     * A gap, accepted: an index that comes in as a parameter isn't traced to its load, so the element may be older than
     * any CPU would give. Taking it to depend on every load would hide the common bug of a plain flag before a call
     * that reads an array.
     */
    @Test
    void anIndexThatIsAParameterIsNotTraced() {
        for (MemoryModel model : MODELS) {
            assertEquals(true, stale("parameter", model), model.toString());
        }
    }
}
