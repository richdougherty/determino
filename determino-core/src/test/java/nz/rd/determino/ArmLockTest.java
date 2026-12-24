package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Test;

/** ARM64 keeps a monitor's entry, an LDAXR, after its thread's earlier volatile stores: a generated program found it didn't. */
class ArmLockTest {
    private static Set<String> outcomes(String method) {
        return Scenario.of(examples.arm.LockAfterRelease.class, method)
                .memoryModel(MemoryModel.ARM64)
                .explore(3, Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
    }

    @Test
    void whatALockGuardsComesAfterAnEarlierVolatileStore() {
        Set<String> seen = outcomes("volatileStore");
        assertTrue(seen.contains("2 1"), seen.toString());
        assertFalse(seen.contains("2 0"), seen.toString());
    }

    @Test
    void whatALockGuardsComesAfterWhatAnotherLockGuarded() {
        Set<String> seen = outcomes("otherLock");
        assertTrue(seen.contains("2 1"), seen.toString());
        assertFalse(seen.contains("2 0"), seen.toString());
    }

    /** JDK 25 makes DMB; STR of the setRelease and enters with a CASA, which doesn't wait for that STR. */
    @Test
    void aLockOrdersNothingAfterASetRelease() {
        Set<String> seen = outcomes("releaseStore");
        assertTrue(seen.contains("2 0"), seen.toString());
    }

    @Test
    void aLockOrdersNothingAfterAnEarlierPlainStore() {
        Set<String> seen = outcomes("plainStore");
        assertTrue(seen.contains("2 0"), seen.toString());
    }
}
