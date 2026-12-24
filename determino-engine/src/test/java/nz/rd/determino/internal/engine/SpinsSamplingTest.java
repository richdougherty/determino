package nz.rd.determino.internal.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.run.Spins;
import org.junit.jupiter.api.Test;

/** Which repeats each {@link Spins} setting departs at. */
class SpinsSamplingTest {
    private static List<Long> tried(Spins spins, long upTo) {
        List<Long> out = new ArrayList<>();
        for (long n = 1; n <= upTo; n++) {
            if (spins.tries(n)) {
                out.add(n);
            }
        }
        return out;
    }

    @Test
    void eachSettingTriesItsSequence() {
        assertEquals(List.of(1L, 2L, 3L, 5L, 8L, 13L, 21L, 34L, 55L, 89L), tried(Spins.FIBONACCI, 100));
        assertEquals(List.of(1L, 2L, 4L, 8L, 16L, 32L, 64L), tried(Spins.DOUBLING, 100));
        assertEquals(100, tried(Spins.EVERY, 100).size());
    }

    /** A million repeats cost a few dozen departures, not a million. */
    @Test
    void aMillionRepeatsAreFewTries() {
        assertEquals(29, tried(Spins.FIBONACCI, 1_000_000).size());
        assertEquals(20, tried(Spins.DOUBLING, 1_000_000).size());
    }
}
