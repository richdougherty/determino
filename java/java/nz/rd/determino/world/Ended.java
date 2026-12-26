package nz.rd.determino.world;

import java.util.Optional;

/**
 * How a run ended.
 *
 * @param why at a point, or nothing can happen any more but perhaps what was held, or it had as many steps as it may
 * @param thread the one that stands at a point
 * @param point which one
 */
public record Ended(Why why, Optional<EmulatedThread> thread, Optional<Point> point, long steps) {
    public enum Why { AT, RESTS, LIMIT }

    /** The thread that stands at a point. */
    public EmulatedThread at() {
        return thread.orElseThrow(() -> new NotReachedException("no thread came to a point: " + this));
    }
}
