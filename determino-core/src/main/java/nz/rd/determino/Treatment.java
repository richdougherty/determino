package nz.rd.determino;

/**
 * How a class is treated, as values of four options read as classes are rewritten ({@link Option#STATE},
 * {@link Option#STEPS}, {@link Option#ORDERING}, {@link Option#CONCURRENT_USE}), and the presets that give all four.
 * Each class is resolved once per program, option by option in that order, from the ranked rules that name it; a
 * rule whose value an earlier option's makes meaningless is passed over for the next.
 *
 * <ul>
 *   <li>{@link #UNDER_TEST}: the program's own classes, by default, and the JDK classes a scenario brings inside: each
 *       run has its own copy, threads switch inside its code, its accesses are ordered as coded.
 *   <li>{@link #THREAD_SAFE}: a copy whose code isn't stepped; each call is one step and a fence (a lock-free read
 *       of the JDK's, {@code ConcurrentHashMap.get}, an acquire only).
 *   <li>{@link #NOT_THREAD_SAFE}: a copy whose code isn't stepped, called as it is; two threads using one object with
 *       nothing ordering them, one changing it, end the run ({@code CONCURRENT_USE}).
 *   <li>{@link #STATELESS}: the host's class, shared by every run, called as it is.
 * </ul>
 *
 * <p>The built-in rules give each class one (the program's default and the JDK's table); {@link Sandbox#treat} gives a
 * scenario's own.
 */
public enum Treatment {
    UNDER_TEST(State.PER_RUN, Steps.INSIDE, Ordering.AS_CODED, ConcurrentUse.EXPLORED),
    THREAD_SAFE(State.PER_RUN, Steps.AT_CALLS, Ordering.SYNCHRONISED, ConcurrentUse.EXPLORED),
    NOT_THREAD_SAFE(State.PER_RUN, Steps.AT_CALLS, Ordering.NONE, ConcurrentUse.REPORTED),
    STATELESS(State.HOST, Steps.NONE, Ordering.NONE, ConcurrentUse.EXPLORED);

    /** Whose state the class's statics are. */
    public enum State {
        /** Each run has its own copy of the class: its own statics, its own initialisation. */
        PER_RUN,
        /** The host JVM's class, shared by every run. */
        HOST
    }

    /** Where threads may switch in the class's code. Needs {@link State#PER_RUN}, but for {@link #NONE}. */
    public enum Steps {
        /** Inside its code: its fields and array elements are locations, its locks, parks and waits steps. */
        INSIDE,
        /** At calls into it only: its own code runs unseen, as one step. */
        AT_CALLS,
        /** Nowhere: the host's code, called as it is. */
        NONE
    }

    /** What orders a call into the class with other threads' actions. */
    public enum Ordering {
        /** As its code is written, each access under the memory model. Exactly where {@link Steps#INSIDE}. */
        AS_CODED,
        /** A call is a fence: it may synchronise with any thread. */
        SYNCHRONISED,
        /** Nothing: a call orders nothing. */
        NONE
    }

    /** What two threads using one object of the class with nothing ordering them does. */
    public enum ConcurrentUse {
        /**
         * Nothing more: the search explores it as it explores any access. Where the class's own code takes no steps, each
         * call on the object is one, whole, and a search tries the calls in either order.
         */
        EXPLORED,
        /**
         * It ends the run ({@code CONCURRENT_USE}), where one use changes the object. Only where
         * {@link Steps#AT_CALLS} and {@link Ordering#NONE}: a call the run can't see inside and that orders nothing.
         */
        REPORTED
    }

    private final State state;
    private final Steps steps;
    private final Ordering ordering;
    private final ConcurrentUse concurrentUse;

    Treatment(State state, Steps steps, Ordering ordering, ConcurrentUse concurrentUse) {
        this.state = state;
        this.steps = steps;
        this.ordering = ordering;
        this.concurrentUse = concurrentUse;
    }

    public State state() {
        return state;
    }

    public Steps steps() {
        return steps;
    }

    public Ordering ordering() {
        return ordering;
    }

    public ConcurrentUse concurrentUse() {
        return concurrentUse;
    }
}
