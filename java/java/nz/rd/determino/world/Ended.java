package nz.rd.determino.world;

import java.util.Optional;

/**
 * How a run ended.
 *
 * @param why whether it is at a point, nothing more can happen except perhaps what was held, or it had as many steps as
 *     allowed
 * @param thread the thread that stands at a point
 * @param point which point
 */
public record Ended(Why why, Optional<EmulatedThread> thread, Optional<Point> point, long steps) {
    public enum Why { AT, RESTS, LIMIT }

    /** The thread that stands at a point. */
    public EmulatedThread at() {
        return thread.orElseThrow(() -> new NotReachedException("no thread came to a point: " + this));
    }
}
