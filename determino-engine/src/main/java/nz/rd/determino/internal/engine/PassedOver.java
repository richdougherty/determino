package nz.rd.determino.internal.engine;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import nz.rd.determino.run.Choice;
import nz.rd.determino.run.Reduction;
import nz.rd.determino.run.SearchResult;

/**
 * The steps that a run's departures passed over and that nothing has raced with yet
 * ({@link Reduction#NEEDED_DEPARTURES}), and what raced with those that something has.
 */
final class PassedOver {
    /** A departure: {@code went} stepped before {@code usual}. */
    record Passed(Choice.View went, Choice.View usual) {}

    /** Agents a departure passed over, with what the step did that each was about to take, until something conflicts with it. */
    // Linked: iterated at every step, and a HashMap's iterator starts with a walk of its table, however few it holds.
    private final Map<String, Op> steps = new LinkedHashMap<>();
    /** For each of those, who it was and who went before it. */
    private final Map<String, Passed> by = new HashMap<>();
    /** What has raced with a passed-over step so far, in order. */
    private final List<Supplier<String>> raced = new ArrayList<>();

    /**
     * What raced with the steps passed over, in order ({@link SearchResult#races}). Put into words only when asked,
     * which is for a run that gives a new outcome.
     */
    List<String> races() {
        return raced.stream().map(Supplier::get).toList();
    }

    boolean isEmpty() {
        return steps.isEmpty();
    }

    /** The agents passed over that still wait for something to race with their steps. */
    Set<String> agents() {
        return steps.isEmpty() ? Set.of() : Set.copyOf(steps.keySet());
    }

    Collection<Op> ops() {
        return steps.values();
    }

    /** {@code did} is what the step passed over did, in the run that took it ({@link Recorded.Did}). */
    void add(Passed p, Op did) {
        steps.put(p.usual().id(), did);
        by.put(p.usual().id(), p);
    }

    /** The step {@code id} was passed over with, if it waits; else null. */
    Op waiting(String id) {
        return steps.get(id);
    }

    /** {@code id}, which waited, waits no longer: who it was, and who went before it. */
    Passed remove(String id) {
        steps.remove(id);
        return by.remove(id);
    }

    void raced(Passed by, Supplier<String> with) {
        raced.add(() -> by.went() + " went before " + by.usual() + ", which " + with.get());
    }

    /** Drops each step that {@code racing} holds for, saying what raced with it. */
    void raced(Predicate<Op> racing, Function<Op, String> with) {
        if (steps.isEmpty()) {
            return;
        }
        for (var it = steps.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Op> e = it.next();
            if (racing.test(e.getValue())) {
                Op op = e.getValue();
                raced(by.remove(e.getKey()), () -> with.apply(op));
                it.remove();
            }
        }
    }
}
