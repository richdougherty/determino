package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** The depth property: a typo must fail the build, not quietly run everything at full depth (or at smoke). */
class TestDepthTest {
    @Test
    void smokeCapsAnExhaustiveSearchAndNormalLeavesItWhole() {
        String was = System.getProperty("determino.test.depth");
        try {
            System.setProperty("determino.test.depth", "smoke");
            assertEquals(TestDepth.SMOKE_RUNS, TestDepth.maxRuns(50_000));
            assertEquals(10, TestDepth.maxRuns(10));
            System.setProperty("determino.test.depth", "normal");
            assertEquals(50_000, TestDepth.maxRuns(50_000));
            System.setProperty("determino.test.depth", "smok");
            assertThrows(IllegalArgumentException.class, TestDepth::smoke);
        } finally {
            if (was == null) System.clearProperty("determino.test.depth");
            else System.setProperty("determino.test.depth", was);
        }
    }
}
