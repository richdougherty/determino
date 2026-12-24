package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import nz.rd.determino.internal.engine.SystemProperties;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Test;

/**
 * A thread waiting for the baton parks at once unless {@code determino.internal.spinsBeforePark} says to spin first (a
 * 2,000-turn measurement showed no gain), and the property is read once, not on every hand-over.
 */
class SpinBeforeParkTest {
    @Test
    void noSpinByDefaultAndThePropertyIsReadOnce() {
        assertNull(System.getProperty(SystemProperties.INTERNAL_SPINS_BEFORE_PARK), "the build sets no spin");
        assertEquals(0, ProgramThread.SPINS_BEFORE_PARK);
        System.setProperty(SystemProperties.INTERNAL_SPINS_BEFORE_PARK, "not a number");
        try {
            // Read once, when the class was loaded: a later value, even a malformed one, isn't read on a hand-over.
            assertEquals(Outcome.Kind.FINISHED, Engine.run(Programs.racyCounter(2), new Config(Oracle.usual())).kind());
            assertEquals(0, ProgramThread.SPINS_BEFORE_PARK);
        } finally {
            System.clearProperty(SystemProperties.INTERNAL_SPINS_BEFORE_PARK);
        }
    }
}
