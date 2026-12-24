package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** A timeout too long to add to the clock is a wait with no timeout, not one that has already passed. */
public class LongTimeoutsTest {
    @Test
    void theLongestTimeoutsWaitForWhatTheyWaitFor() {
        Scenario s = Scenario.main(examples.time.WaitsAlmostForever.class)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.SEQUENTIAL);
        assertEquals(
                "waited: ready true parked: time passed false joined: alive false",
                s.run(Oracle.usual()).label());
    }

    /** A nanosecond more, rounded up to a millisecond as the JDK does, stays the longest timeout there is. */
    @Test
    void theLongestTimeoutsAndANanosecondWaitForWhatTheyWaitFor() {
        Scenario s = Scenario.main(examples.time.WaitsAlmostForeverAndANano.class)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.SEQUENTIAL);
        assertEquals("slept: interrupted true waited: ready true joined: alive false", s.run(Oracle.usual()).label());
    }

    /** Negative timeouts, and nanoseconds outside a millisecond, are refused with the JDK's own messages. */
    @Test
    void badTimeoutsAreRefusedAsTheJdkRefusesThem() {
        Scenario s = Scenario.main(examples.time.BadTimeouts.class)
                .edition(Edition.E2026_12_MINIMAL)
                .memoryModel(MemoryModel.SEQUENTIAL);
        assertEquals( // As the JDK's (21) gives them, run outside determino.
                "sleep(-1): timeout value is negative"
                        + " sleep(MIN): timeout value is negative"
                        + " sleep(-1, 0): timeout value is negative"
                        + " sleep(0, -1): nanosecond timeout value out of range"
                        + " sleep(0, 1000000): nanosecond timeout value out of range"
                        + " wait(-1): timeout value is negative"
                        + " wait(-1) unowned: timeout value is negative"
                        + " wait(0, 1000000): nanosecond timeout value out of range"
                        + " join(-1): timeout value is negative"
                        + " join(0, -1): nanosecond timeout value out of range",
                s.run(Oracle.usual()).label());
    }
}
