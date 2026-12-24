package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.HandleFence;
import java.util.Set;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A {@code VarHandle} fence called through a method handle is that fence, not a call into the JDK that may do anything. */
@Tag("reproducer")
class HandleFenceTest {
    private static Set<String> outcomes(MemoryModel model, String fence) {
        return Scenario.of(HandleFence.class, "storeBuffering", fence)
                .memoryModel(model)
                .explore(2, Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
    }

    private static final Set<String> ONE_AT_MOST = Set.of("0, 1", "1, 0", "1, 1");

    /** Each thread's store may still wait in its buffer as it loads: a release fence keeps no store before a load. */
    @Test
    void aReleaseFenceLetsBothStoresWait() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.JMM}) {
            assertEquals(Set.of("0, 0", "0, 1", "1, 0", "1, 1"), outcomes(m, "releaseFence"), m.toString());
        }
    }

    /** HotSpot makes a release fence {@code DMB ISH} on AArch64, a full barrier. */
    @Test
    void aReleaseFenceIsAFullOneOnArm() {
        assertEquals(ONE_AT_MOST, outcomes(MemoryModel.ARM64, "releaseFence"));
    }

    @Test
    void aFullFenceLetsOneAtMost() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.X86_64, MemoryModel.ARM64, MemoryModel.JMM}) {
            assertEquals(ONE_AT_MOST, outcomes(m, "fullFence"), m.toString());
        }
    }

    /** Fences that order only their own thread are no places to switch: twenty of them don't each cost the search a run. */
    @Test
    void aReleaseFenceIsNoPlaceToSwitch() {
        for (MemoryModel m : new MemoryModel[] {MemoryModel.SEQUENTIAL, MemoryModel.ARM64, MemoryModel.JMM}) {
            SearchResult r = Scenario.of(HandleFence.class, "fences", "releaseFence", 20)
                    .memoryModel(m)
                    .explore(1, Reduction.NEEDED_DEPARTURES);
            assertEquals(Set.of("1"), r.outcomes().keySet());
            assertTrue(r.runs() <= 10, m + ": " + r.runs() + " runs");
        }
    }
}
