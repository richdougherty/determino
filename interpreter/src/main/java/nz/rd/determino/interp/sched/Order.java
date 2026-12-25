package nz.rd.determino.interp.sched;

import java.util.List;

/**
 * A search: makes one run after another, by giving each somebody who chooses. It knows of no machine, only of choices, and of what the
 * runs before chose. The loop around it (Referee.search) makes the runs, holds the bounds and keeps what was found.
 */
public interface Order {
    /** As it is named in an answer: {@code "depth first"}. */
    String name();

    /** Who chooses in the next run; null: nothing is left to try. */
    Chooser next();

    /** What the run chose for which {@link #next} was asked last: every choice with more than one option, in order, up to the run's end. */
    void ended(List<Trace.Choice> chose);

    /** The runs have other choices from now on (one more place where threads can be stopped): what was learnt from the choices before is of no use. */
    void startOver();

    /** Whether "nothing left" means that every list of choices was had. */
    boolean canHaveAll();

    /**
     * Whether everything that can follow from a choice is tried before anything else is: then a run may be left out for what was tried
     * before it (states seen, sleep sets). With any other order nothing of the kind is left out. An order that is it only in some of its
     * runs says so of the run that {@link #next} gave last, and before the first run says true.
     */
    default boolean depthFirst() {
        return false;
    }
}
