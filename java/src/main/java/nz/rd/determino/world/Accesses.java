package nz.rd.determino.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a thread touched on a stretch of its run: the result of {@link EmulatedThread#accesses}.
 *
 * @param thread the thread's name, or its identifier if it has none
 * @param reached whether the thread reached one of the points; otherwise it stopped at the step limit or could not go on
 *     alone
 * @param steps the number of steps of the stretch
 * @param places an {@link AccessSummary} for each value and each monitor, ordered by address. Objects that the thread made on the
 *     stretch are left out, because no other thread had them at the start.
 */
public record Accesses(String thread, boolean reached, long steps, List<AccessSummary> places) {
    public Accesses {
        places = List.copyOf(places);
    }

    /**
     * Returns the places that this stretch and another both touch, where the order of the two threads can matter: values
     * that at least one of them stores to, and monitors that both use. Both stretches have to start from the same moment
     * of the same world, so that an address means the same object in both.
     */
    public List<Conflict> conflictsWith(Accesses other) {
        Map<Long, AccessSummary> theirs = new HashMap<>();
        other.places.forEach(t -> theirs.put(t.address(), t));
        List<Conflict> all = new ArrayList<>();
        for (AccessSummary a : places) {
            AccessSummary b = theirs.get(a.address());
            if (b == null) {
                continue;
            }
            boolean bothAccess = a.loads() + a.stores() > 0 && b.loads() + b.stores() > 0;
            if ((bothAccess && a.stores() + b.stores() > 0) || (a.monitor() > 0 && b.monitor() > 0)) {
                all.add(new Conflict(a.name(), a, b));
            }
        }
        return all;
    }

    @Override
    public String toString() {
        return thread + ": " + places.size() + " places in " + steps + " steps" + (reached ? "" : ", point not reached");
    }
}
