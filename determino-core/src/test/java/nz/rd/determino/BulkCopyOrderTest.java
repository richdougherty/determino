package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/** {@link Sandbox#bulkCopyOrder}: a racing reader of {@code System.arraycopy} may see its end before its start. */
class BulkCopyOrderTest {
    private static Set<String> outcomes(Scenario s) {
        return s.edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.SEQUENTIAL)
                .explore(3, Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
    }

    @Test
    void aCopyMayGoBackward() {
        Set<String> on = outcomes(Scenario.of(examples.anomalies.CopyPrefix.class, "run").bulkCopyOrder(true));
        assertTrue(on.contains("1 0"), on.toString());
    }

    @Test
    void ascendingWithoutIt() {
        Set<String> off = outcomes(Scenario.of(examples.anomalies.CopyPrefix.class, "run"));
        assertFalse(off.contains("1 0"), off.toString());
        assertTrue(off.contains("1 1") && off.contains("0 0"), off.toString());
    }
}
