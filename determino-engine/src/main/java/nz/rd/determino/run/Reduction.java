package nz.rd.determino.run;

/** Which runs a search may leave out as equivalent to one it makes. */
public enum Reduction {
    /** None: every run within the bound. */
    NONE,
    /**
     * Only runs whose every departure is before a step that something raced with. Loses no outcome within a
     * bound, but for the wording of a {@link Outcome.Kind#CONCURRENT_USE}: of a race found in one order, the report in
     * the other may be missing, or the one that comes after more of the program's output.
     */
    NEEDED_DEPARTURES,
    /** Sleep sets. Loses no outcome only when there is no bound. */
    SLEEP_SETS
}
