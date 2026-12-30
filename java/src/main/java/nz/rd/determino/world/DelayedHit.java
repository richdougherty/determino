package nz.rd.determino.world;

import java.util.Objects;
import java.util.Optional;

/**
 * A run in which one thread was held at a point until the others were idle: an entry of {@link DelayedHits}.
 *
 * @param number which time the point was reached in the run without a delay, from 1, as {@link World#trace} counts
 * @param thread the name of the thread that was held, if it has one
 * @param location where it stood
 * @param outcome what the test's function returned; null if it threw
 * @param error what it threw, such as an {@link AssertionError}; null if it returned
 * @param otherSteps the number of steps that the other threads took while it was held: many more than in the other runs if they stayed
 *     busy
 */
public record DelayedHit<O>(int number, Optional<String> thread, String location, O outcome, Throwable error, long otherSteps) {
    boolean differs(O baseline) {
        return error != null || !Objects.deepEquals(outcome, baseline);
    }

    @Override
    public String toString() {
        return "hit " + number + ", " + thread.orElse("a thread") + " held at " + location + ": "
                + (error != null ? error : FaultSweep.shown(outcome));
    }
}
