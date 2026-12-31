package nz.rd.determino.world;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A run without a delay, and one for each time that a thread reached a point, with that thread held there until the others were
 * idle: the result of {@link World#eachDelayedHit}.
 *
 * @param baseline the outcome without a delay
 * @param runs the runs with a delay, each on a copy of the world
 * @param cut whether the point was reached more often than was tried
 * @param unreached why the point was not reached at all, as far as it is known; empty if it was
 */
public record DelayedHits<O>(O baseline, List<DelayedHit<O>> runs, boolean cut, Optional<String> unreached) {
    /** Those of the runs whose outcome differs from the baseline, or that threw. */
    public List<DelayedHit<O>> different() {
        return runs.stream().filter(r -> r.differs(baseline)).toList();
    }

    /** The number of runs and the baseline, and then a line for each run that differs. */
    @Override
    public String toString() {
        List<DelayedHit<O>> different = different();
        String head = runs.size() + (runs.size() == 1 ? " run" : " runs") + " with one hit delayed, " + different.size()
                + (different.size() == 1 ? " differs" : " differ") + " from the baseline " + FaultSweep.shown(baseline)
                + (cut ? ", and the point was reached more often than was tried" : "")
                + unreached.map(u -> "; " + u).orElse("");
        return Stream.concat(Stream.of(head), different.stream().map(DelayedHit::toString)).collect(Collectors.joining("\n"));
    }
}
