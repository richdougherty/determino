package nz.rd.determino.internal.engine;

import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Schedule;

/** What an oracle of determino's own asks of the engine besides its choices: a replayed schedule's, and a script's. */
public interface Steering {
    /** What {@code oracle} asks: nothing, unless it is one of these too. */
    static Steering of(Oracle oracle) {
        return oracle instanceof Steering s ? s : new Steering() {};
    }

    /**
     * The machine's agents this oracle holds back, and over which stretches of the run ({@link Schedule.Hold}): a
     * replayed schedule's. None by default.
     */
    default java.util.List<Schedule.Hold> holds() {
        return java.util.List.of();
    }

    /**
     * Whether a run made with this oracle is made without fairness (a thread passed over for too long goes next): a replayed
     * schedule's word that its run was made so ({@link Schedule#unfair}). False by default.
     */
    default boolean unfair() {
        return false;
    }

    /**
     * How many steps the others may take before a thread this oracle {@link #keeps} waiting is overdue, where that is more
     * than fairness allows; 0, the default, if it asks for no more. Asked once, as the run starts.
     */
    default int keptPatience() {
        return 0;
    }

    /** Whether this oracle keeps the thread of that name waiting now, on purpose: {@link #keptPatience}. */
    default boolean keeps(String thread) {
        return false;
    }
}
