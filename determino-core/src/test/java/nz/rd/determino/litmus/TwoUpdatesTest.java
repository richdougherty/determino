package nz.rd.determino.litmus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.memory.TwoUpdates;
import java.util.Set;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Two read-modify-writes of one thread, in a mode that orders nothing: whether the second may read behind the first. */
class TwoUpdatesTest {
    private static Set<String> outcomes(MemoryModel model, String method, Object... args) {
        SearchResult r = Scenario.of(TwoUpdates.class, method, args)
                .memoryModel(model)
                .edition(Edition.E2026_12_MINIMAL)
                .explore(2, Reduction.NEEDED_DEPARTURES);
        assertTrue(r.complete(), model + " " + method);
        return r.outcomes().keySet();
    }

    /** POWER has one reservation: a load-and-reserve waits for the earlier one. */
    @Test
    @Tag("reproducer")
    void onPowerTheyReadInOrder() {
        Set<String> inOrder = Set.of("0 0", "0 1", "1 1");
        assertEquals(inOrder, outcomes(MemoryModel.POWER, "messagePassing", true));
        assertEquals(inOrder, outcomes(MemoryModel.POWER, "messagePassing", false));
        assertEquals(inOrder, outcomes(MemoryModel.POWER, "thenAMonitor"));
    }
}
