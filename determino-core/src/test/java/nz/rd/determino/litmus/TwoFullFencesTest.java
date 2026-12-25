package nz.rd.determino.litmus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import examples.litmus.TwoFullFences;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.Edition;
import nz.rd.determino.MemoryModel;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.SearchResult;
import org.junit.jupiter.api.Test;

/** What {@code X86_64} makes of a full fence that C2 leaves out. */
class TwoFullFencesTest {
    /**
     * Pins an accepted gap. In {@code x = 1; fullFence(); r = y; fullFence()}, C2 on x86-64 leaves out the first
     * fence, up to JDK 26, and two such threads often both read 0 (HotSpot 21 and 25). It is a bug of the JDK, fixed in
     * 27 (JDK-8379260): {@code fullFence} promises that the load stays after the store. The model keeps that promise,
     * as to know which fences C2 leaves out it would need to see what follows them in the compiled code.
     */
    @Test
    void theFirstOfTwoFullFencesHolds() {
        assertEquals(Set.of("0 1", "1 0", "1 1"), outcomes(2));
    }

    @Test
    void oneFullFenceHoldsAndNoneLetsTheLoadGoFirst() {
        assertEquals(Set.of("0 1", "1 0", "1 1"), outcomes(1));
        assertEquals(Set.of("0 0", "0 1", "1 0", "1 1"), outcomes(0));
    }

    private static Set<String> outcomes(int fences) {
        SearchResult r = Scenario.of(TwoFullFences.class, "run", fences)
                .edition(Edition.E2026_12_TYPICAL)
                .memoryModel(MemoryModel.X86_64)
                .explore(3);
        assertTrue(r.complete(), "the search was cut off");
        Set<String> trimmed = new TreeSet<>();
        r.outcomes().keySet().forEach(o -> trimmed.add(o.strip()));
        return trimmed;
    }
}
