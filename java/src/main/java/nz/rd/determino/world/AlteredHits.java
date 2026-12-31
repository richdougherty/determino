package nz.rd.determino.world;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A run without a change, and one for each time that a thread reached a point, with something done to that thread there: the
 * result of {@link World#eachAlteredHit}.
 *
 * @param baseline the outcome without a change
 * @param runs the runs with a change, each on a copy of the world
 * @param cut whether the point was reached more often than was tried
 * @param unreached why the point was not reached at all, as far as it is known; empty if it was
 */
public record AlteredHits<O>(O baseline, List<AlteredHit<O>> runs, boolean cut, Optional<String> unreached) {
    /** Those of the runs whose outcome differs from the baseline, or that threw. */
    public List<AlteredHit<O>> different() {
        return runs.stream().filter(r -> r.differs(baseline)).toList();
    }

    /** The number of runs and the baseline, and then a line for each run that differs. */
    @Override
    public String toString() {
        List<AlteredHit<O>> different = different();
        String head = runs.size() + (runs.size() == 1 ? " run" : " runs") + " with one hit altered, " + different.size()
                + (different.size() == 1 ? " differs" : " differ") + " from the baseline " + FaultSweep.shown(baseline)
                + (cut ? ", and the point was reached more often than was tried" : "")
                + unreached.map(u -> "; " + u).orElse("");
        return Stream.concat(Stream.of(head), different.stream().map(AlteredHit::toString)).collect(Collectors.joining("\n"));
    }
}
