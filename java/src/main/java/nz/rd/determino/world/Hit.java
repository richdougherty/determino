package nz.rd.determino.world;

import java.util.Optional;

/**
 * One time that a thread reached a point: an entry of {@link World#trace}.
 *
 * @param number which time it was, from 1; {@link World#eachDelayedHit} counts the same way
 * @param thread the name of the thread, if it has one
 * @param location where it stood, such as {@code Shop.record:6}
 * @param step the number of steps from the beginning of the trace
 * @param shown what the script's function returned for it
 */
public record Hit<T>(int number, Optional<String> thread, String location, long step, T shown) {
    @Override
    public String toString() {
        return number + "  step " + step + "  " + thread.orElse("?") + "  " + location + (shown == null ? "" : "  " + shown);
    }
}
