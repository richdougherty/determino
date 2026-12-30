package nz.rd.determino.world;

/**
 * A place that two threads both touch, where at least one stores or both use the monitor: an entry of
 * {@link Accesses#conflictsWith}.
 *
 * @param name the place, as {@link AccessSummary#name} has it
 * @param first the first thread's touch of it
 * @param second the second thread's touch of it
 */
public record Conflict(String name, AccessSummary first, AccessSummary second) {
    @Override
    public String toString() {
        return name + ": " + first + " | " + second;
    }
}
