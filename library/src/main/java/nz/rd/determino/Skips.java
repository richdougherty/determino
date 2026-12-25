package nz.rd.determino;

/** The ways in which a search leaves runs out, all but the last since it takes them for others over again. Each can be switched off, to hold the search against itself: {@link Setup#without}. */
public enum Skips {
    /** A run stops where it comes to a world that another run was in: what follows was or will be had from there. */
    STATES_SEEN("states seen before"),
    /** Of two steps that don't touch each other, one order is enough. Used where {@link #STATES_SEEN} isn't. */
    ORDERS_OF_INDEPENDENT_STEPS("orders of independent steps"),
    /** A thread isn't stopped at a place that no two threads were found to race on. */
    STOPS_AT_QUIET_PLACES("stops at places where no two threads were found to meet"),
    /**
     * A class of the JDK's that a run initializes while threads run is initialized before the first starts: who does it, and that another
     * waits for it, isn't tried, and what its initializer reads may be older than in a run where a thread did it.
     */
    WHO_INITIALIZES_THE_JDK("the JDK's own classes are initialized before the program's threads start");

    private final String words;

    Skips(String words) {
        this.words = words;
    }

    @Override
    public String toString() {
        return words;
    }
}
