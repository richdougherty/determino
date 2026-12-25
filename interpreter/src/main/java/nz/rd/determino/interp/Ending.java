package nz.rd.determino.interp;

/** How a run ended. After a power failure: how the machine that was started next did, or {@link #CRASHED} if there was none. */
public enum Ending {
    RETURNED,
    /** With an exception that nothing caught, in any of its threads. */
    THREW,
    /** Threads were left that could never go on. */
    STUCK,
    /** One thread threw, and others were left that could never go on. */
    THREW_AND_STUCK,
    /** Its threads can go round for ever: they came back to a state they were in, and no order that the search tried ends the program from there. */
    SPINS,
    CRASHED,
    /** It hadn't ended at the bound on a run's steps. */
    CUT,
    /** Whoever looked on ended it. */
    LEFT,
    /** It met something that has no model: this says nothing of the program. */
    NOT_MODELLED,
    /** No run of the program: a processor's guess turned out wrong, or it is one that the search has had. */
    NO_RUN;

    /** Whether it ended so, perhaps among other things: {@link #THREW_AND_STUCK} is {@link #STUCK} too. */
    public boolean is(Ending e) {
        return this == e || (this == THREW_AND_STUCK && (e == THREW || e == STUCK));
    }
}
