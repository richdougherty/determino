package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * A thread scanning a large array under a non-multi-copy-atomic model costs in proportion to the array, not its
 * square. Each view was a copied map, and a thread's view gains a location per element it touches: LZ4's high
 * compressor took over 17 minutes on 5 kB under ARM32. Counted in slots copied making views, so it isn't flaky.
 */
class ArrayScanCostTest {
    private static long copied(MemoryModel model, String method) {
        long before = NonMca.View.slotsCopied;
        Outcome o = Scenario.of(examples.models.ArrayScan.class, method)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(model)
                .run(Oracle.usual());
        assertEquals(Outcome.Kind.FINISHED, o.kind(), o.toString());
        return NonMca.View.slotsCopied - before;
    }

    @Test
    void scanCostGrowsWithTheArrayNotItsSquare() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.ARM32, MemoryModel.POWER}) {
            long two = copied(m, "scan2k");
            long four = copied(m, "scan4k");
            // Linear doubles; quadratic quadruples (copied maps gave about 4x and millions of slots).
            assertTrue(four < 3 * two, m + ": " + two + " slots for 2k, " + four + " for 4k");
            assertTrue(four < 400L * 4096, m + ": " + four + " slots for a 4k scan");
        }
    }
}
