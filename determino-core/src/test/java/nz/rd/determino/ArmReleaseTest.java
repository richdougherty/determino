package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/**
 * ARM64's release store (STLR) is ordered after its thread's earlier loads, not only its earlier stores. Pins today's
 * behaviour: {@code Arm.writePre} joins only the earlier stores' view for a release, but this shape's load is still
 * ordered first through its write dependencies, so the forbidden outcome isn't offered.
 */
class ArmReleaseTest {
    private static Set<String> outcomes(MemoryModel model) {
        return Scenario.of(examples.arm.ReleaseAfterLoads.class, "run")
                .memoryModel(model)
                .explore(3, Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
    }

    @Test
    void aVolatileStoreIsOrderedAfterAnEarlierLoadItDoesNotDependOn() {
        Set<String> arm = outcomes(MemoryModel.ARM64);
        assertTrue(arm.contains("1 1 1"), arm.toString());
        assertFalse(arm.contains("1 1 0"), arm.toString());
    }
}
