package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import nz.rd.determino.run.Reduction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * {@link Sandbox#identityHashBits}: identity hashes that collide. Lock ordering by identity hash without a tie-breaker
 * deadlocks only when two hashes are equal, which 31 bits make too rare for a test to meet.
 */
@Tag("reproducer")
class IdentityHashBitsTest {
    private static Set<String> outcomes(Scenario s) {
        return s.edition(Edition.E2026_12_MINIMAL)
                .explore(2, Reduction.NEEDED_DEPARTURES)
                .outcomes()
                .keySet();
    }

    @Test
    void lockOrderingByIdentityHashDeadlocksWhenHashesCollide() {
        Scenario s = Scenario.of(examples.anomalies.HashOrderedLocks.class, "run");
        boolean deadlocked = false;
        for (long salt = 0; salt < 4 && !deadlocked; salt++) {
            Set<String> o = outcomes(s.identityHashBits(1).hashSalt(salt));
            deadlocked = o.stream().anyMatch(k -> k.startsWith("DEADLOCK"));
        }
        assertTrue(deadlocked, "one salt of four should give the two accounts one hash");
    }

    @Test
    void withFullHashesItNeverDeadlocks() {
        Scenario s = Scenario.of(examples.anomalies.HashOrderedLocks.class, "run");
        for (long salt = 0; salt < 4; salt++) {
            Set<String> o = outcomes(s.hashSalt(salt));
            assertFalse(o.stream().anyMatch(k -> k.startsWith("DEADLOCK")), o.toString());
        }
    }

    /** As every option, it is said by describe() and set by name, so a replay without it warns. */
    @Test
    void itIsSaidAndSetByName() {
        Scenario s = Scenario.main(examples.RacyCounter.class).edition(Edition.E2026_12_MINIMAL);
        assertEquals("SEQUENTIAL 2026-12-minimal identityHashBits=2", s.identityHashBits(2).describe());
        assertEquals(s.identityHashBits(2).describe(), Option.with(s, "identityHashBits=2").describe());
    }
}
