package nz.rd.determino.interp.sched;

/**
 * Everything in a run that is not decided by the program is decided here: which thread goes next, which pending store
 * reaches memory, which write a read takes, whether a collection happens, whether a wait times out. A run is its list
 * of choices, so the same list gives the same run.
 */
public interface Chooser {
    /** One of 0 to {@code n - 1}; {@code kind} says what is chosen, for traces. Called only with {@code n >= 2}. */
    int choose(String kind, int n);

    /** Which of the steps that could come next does, by their doers' names. Asked at every step, also when only one could come. */
    default int next(java.util.List<Long> actors) {
        return actors.size() == 1 ? 0 : choose("step", actors.size());
    }

    /**
     * Which of the things that could happen next does: the machine's one question at every point, with all that the
     * threads, their processors and the world could do side by side ({@link Offer}). A chooser that only wants
     * numbers leaves this as it is and is asked {@link #next} with the doers.
     */
    default int pick(java.util.List<Offer> offers) {
        java.util.List<Long> doers = new java.util.ArrayList<>(offers.size());
        for (Offer o : offers) {
            doers.add(o.doer());
        }
        return next(doers);
    }

    /** From here on choices are open (true) or each is the first (false): see the guest's Search. A chooser with no search ignores it. */
    default void open(boolean open) {}

    /** Whether choices are open now. */
    default boolean isOpen() {
        return true;
    }

    /** Whether the next choice is one that no earlier run of a search has come to: open, and beyond what is replayed. */
    default boolean fresh() {
        return false;
    }

    /** Somebody else has chosen {@code pick} here: to be written down, by one who writes, and nothing to vary. */
    default void told(String kind, int n, int pick) {}

    /** Whether a search tries every option that is offered here: false where somebody else takes one, so that the others are none it has had. */
    default boolean triesAll() {
        return true;
    }

    /** Always the first: the run in which each thread goes as far as it can before the next. */
    Chooser FIRST = (kind, n) -> 0;

    static Chooser random(long seed) {
        java.util.Random r = new java.util.Random(seed);
        return (kind, n) -> r.nextInt(n);
    }
}
