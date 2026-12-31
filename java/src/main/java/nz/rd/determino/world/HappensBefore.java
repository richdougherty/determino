package nz.rd.determino.world;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What puts one access after another: the result of {@link World#happensBefore}. Printed, it shows the first access, the steps, and
 * the second access.
 *
 * @param first the access that came first in the run
 * @param second the other one
 * @param steps how the second thread came after the first access: each pair of a release and an acquire, such as an unlock and the
 *     next lock of the same monitor, passes the order on to one more thread. Empty if one thread did both
 */
public record HappensBefore(Race.Access first, Race.Access second, List<Step> steps) {
    /**
     * One step that orders two threads.
     *
     * @param thread the thread
     * @param threadName its name at that time
     * @param event the step, such as {@code unlock shop.Till@449608} or {@code store shop.Till.open = 1}
     * @param location where the thread stood, as in {@link Race.Access}
     * @param step the world's step count at that step
     */
    public record Step(EmulatedThread thread, String threadName, String event, String location, long step) {
        @Override
        public String toString() {
            return step + "  " + threadName + "  " + event + "  at " + location;
        }
    }

    @Override
    public String toString() {
        return Stream.of(Stream.of(shown(first)), steps.stream().map(s -> "  " + s), Stream.of(shown(second)))
                .flatMap(s -> s).collect(Collectors.joining("\n"));
    }

    private static String shown(Race.Access a) {
        return a.step() + "  " + a.threadName() + "  " + a.op().name().toLowerCase(Locale.ROOT) + "  at " + a.location();
    }
}
