package nz.rd.determino.world;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What a program comes to for each other order of the two accesses of a race or of an update that can be lost: the result of
 * {@link World#tryRace(Race, java.util.function.Function)}.
 *
 * @param race the {@link Race} or {@link LostUpdate}
 * @param baseline the outcome with no thread held
 * @param runs an entry for each order tried
 */
public record TriedRace<O>(Object race, O baseline, List<TriedOrder<O>> runs) {
    /** Those of the runs that came about and whose outcome differs from the baseline, or that threw. */
    public List<TriedOrder<O>> different() {
        return runs.stream().filter(r -> r.differs(baseline)).toList();
    }

    /** The race, the baseline, and every order with its outcome. */
    @Override
    public String toString() {
        int different = different().size();
        String head = runs.size() + " orders; " + different + (different == 1 ? " differs" : " differ") + " from the baseline "
                + FaultSweep.shown(baseline);
        return Stream.concat(Stream.of(race.toString(), head), runs.stream().map(TriedOrder::toString)).collect(Collectors.joining("\n"));
    }
}
