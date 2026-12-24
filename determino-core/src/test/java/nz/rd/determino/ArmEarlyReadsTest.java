package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/**
 * Which reads the ARM64 model lets see a store before it is made: {@code r0 = x; y = 1 || r1 = y; x = 1} giving {@code 1 1}.
 * ARM's rules allow it whatever the modes below. The model gives it for plain stores, and leaves it out where it can't tell
 * that a store doesn't come of the read before it. Found by generated programs (GeneratedLitmusTest); no machine has shown it.
 */
class ArmEarlyReadsTest {
    private static Set<String> outcomes(String method) {
        SearchResult r = Scenario.of(examples.arm.EarlyReads.class, method)
                .edition(Edition.E2026_12_MAXIMAL)
                .memoryModel(MemoryModel.ARM64)
                .search()
                .bound(4)
                .run();
        assertTrue(r.complete(), r::toString);
        return new TreeSet<>(r.outcomes().keySet());
    }

    @Test
    void aPlainStoreIsSeenBeforeItIsMade() {
        assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), outcomes("plain"));
    }

    /** Accepted for now, on the strong side: only a plain or an opaque store is looked for ahead of time. */
    @Test
    void aReleaseStoreIsNot() {
        assertEquals(Set.of("0 0", "0 1", "1 0"), outcomes("release"));
    }

    /** Accepted for now, on the strong side: a store by a VarHandle counts as coming of every read before it in its thread. */
    @Test
    void aVarHandlesStoreIsNotSeenBeforeAReadBeforeIt() {
        assertEquals(Set.of("0 0", "0 1", "1 0"), outcomes("opaque"));
    }
}
