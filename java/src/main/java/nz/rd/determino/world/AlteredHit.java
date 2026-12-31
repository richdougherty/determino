package nz.rd.determino.world;

import java.util.Objects;
import java.util.Optional;

/**
 * A run in which something was done to one thread at a point: an entry of {@link AlteredHits}.
 *
 * @param number which time the point was reached in the run without a change, from 1, as {@link World#trace} counts
 * @param thread the name of the thread, if it has one
 * @param location where it stood
 * @param outcome what the test's function returned; null if it threw
 * @param error what it threw, such as an {@link AssertionError}; null if it returned
 */
public record AlteredHit<O>(int number, Optional<String> thread, String location, O outcome, Throwable error) {
    boolean differs(O baseline) {
        return error != null || !Objects.deepEquals(outcome, baseline);
    }

    @Override
    public String toString() {
        return "hit " + number + ", " + thread.orElse("a thread") + " at " + location + ": "
                + (error != null ? error : FaultSweep.shown(outcome));
    }
}
