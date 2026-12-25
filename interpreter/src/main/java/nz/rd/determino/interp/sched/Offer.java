package nz.rd.determino.interp.sched;

import java.util.ArrayList;
import java.util.List;

/**
 * One of the things that could happen next in the world: who would move, what the move is, and what it touches.
 *
 * <p>At every point the machine offers all that could come next, side by side: a thread's next step, a store
 * that could reach memory, and the world's own moves (time passing to a timer, a collection, the disk refusing,
 * the power failing). Whoever chooses ({@link Chooser#pick}) sees them as one list and may be a script that names
 * one, a rule that strikes some out, or a search that tries each: none needs to know how the machine numbers its
 * doers, and "time passes" can be told from "one more thread" by {@link #mover}.
 *
 * <p>An offer is a plain value. It says:
 * <ul>
 * <li>{@code mover}: which part of the world would move;
 * <li>{@code what}: the move, one of a short fixed list (the kinds of v0.6/effects.md that are steps of their own);
 * <li>{@code thread}: the guest thread it is, or is for (a store of thread 2 landing; thread 2's wait running
 *     out), or -1 where it is nobody's;
 * <li>{@code touches}: the places it reads and writes, by which a search knows that two offers can be taken in
 *     either order with the same result ({@link Sleep.Footprint}; {@code ALL} where it touches everything, as a
 *     power failure does);
 * <li>{@code doer}: a number that is the same for the same doer in every run of a program, by which a recording
 *     says whom it took. Only the machine reads its bits ({@link #of}).
 * </ul>
 *
 * <p><b>What does not come through this door yet</b> and is asked by {@link Chooser#choose} from inside a step:
 * which of the file system's allowed states a power failure leaves,
 * whether a branch is predicted, what a compiler does at a site, and whether the power fails after the program's
 * last step. And time passes by itself when nothing else can move ({@code Machine.timePasses}): there is nothing
 * to choose then. With the world's "slow", a wait running out while others could still go on is offered here.
 */
public record Offer(Mover mover, What what, int thread, Sleep.Footprint touches, long doer) {
    /** Which part of the world moves. The last two have no moves in a world of one machine; they are named so that the list is whole. */
    public enum Mover {
        /** A guest thread takes its next step. */
        THREAD,
        /** A processor, for a thread: a store reaches memory, a load is finished. */
        PROCESSOR,
        /** The JVM round the threads: a collection, a wake for no reason. */
        JVM,
        /** Time: a wait runs out while others could go on, a clock is set. */
        TIME,
        /** The operating system and what it drives: the disk. */
        SYSTEM,
        /** The machine itself: its power. */
        MACHINE,
        /** The network between machines: a packet carried, late, lost; a path cut. */
        NETWORK,
        /** What is outside the world: a person, a signal, a client. */
        OUTSIDE
    }

    /** The moves there are. */
    public enum What {
        /** The thread does its next instruction that others can see (or a stretch that nobody else touches, up to it). */
        STEPS,
        /** An access of a thread's that its processor has not finished is finished: a store reaches memory, a load takes its value. */
        FINISHES,
        /** A store is shown to others before its thread makes it (the older memories that work by promises). */
        SHOWN_EARLY,
        /** A collection: references that may be cleared are, and what follows from that becomes due. */
        COLLECTS,
        /** {@code thread}, in Object.wait or parked, goes on for no reason, as the API allows. */
        WAKES_FOR_NO_REASON,
        /** Time moves on to the end of {@code thread}'s timed wait, though other threads could still go on. */
        WAIT_RUNS_OUT,
        /** The wall clock is set, forward or back. */
        CLOCK_IS_SET,
        /** The next write-out of a file fails. */
        DISK_REFUSES,
        /** The disk is full from now on. */
        DISK_FILLS,
        /** The machine loses its power; what was not stored is gone, and the program starts again on what was. */
        POWER_FAILS
    }

    /**
     * The offer for a doer as the machine numbers them today, in the one place that reads the bits: a thread is its
     * number; an unfinished access has bit 32 set, its thread below and its number from bit 34; the world's moves
     * are told apart from bit 58 up; a store shown early is 2 at bit 60 with its thread from bit 48.
     */
    public static Offer of(long doer, Sleep.Footprint touches) {
        int kind = (int) (doer >>> 58);
        return switch (kind) {
            case 0 -> doer >>> 32 == 0
                    ? new Offer(Mover.THREAD, What.STEPS, (int) doer, touches, doer)
                    : new Offer(Mover.PROCESSOR, What.FINISHES, (int) (doer & 0xffffffffL), touches, doer);
            case 1 -> new Offer(Mover.JVM, What.WAKES_FOR_NO_REASON, (int) (doer & 0xffff), touches, doer);
            case 3 -> new Offer(Mover.MACHINE, What.POWER_FAILS, -1, touches, doer);
            case 4 -> new Offer(Mover.JVM, What.COLLECTS, -1, touches, doer);
            case 5 -> new Offer(Mover.TIME, What.WAIT_RUNS_OUT, (int) (doer & 0xffff), touches, doer);
            case 6 -> new Offer(Mover.TIME, What.CLOCK_IS_SET, -1, touches, doer);
            case 7 -> new Offer(Mover.SYSTEM, What.DISK_REFUSES, -1, touches, doer);
            default -> doer == 8L << 58
                    ? new Offer(Mover.SYSTEM, What.DISK_FILLS, -1, touches, doer)
                    : new Offer(Mover.PROCESSOR, What.SHOWN_EARLY, (int) (doer >>> 48 & 0x3ff), touches, doer);
        };
    }

    /** The offers for doers and what each touches, one for one. */
    public static List<Offer> of(List<Long> doers, List<Sleep.Footprint> touches) {
        List<Offer> offers = new ArrayList<>(doers.size());
        for (int i = 0; i < doers.size(); i++) {
            offers.add(of(doers.get(i), touches.get(i)));
        }
        return offers;
    }

    /** For a person: "thread 2 steps", "processor finishes for thread 1", "time: wait runs out for thread 3", "machine: power fails". */
    @Override
    public String toString() {
        String who = thread < 0 ? "" : mover == Mover.THREAD ? " " + thread : " for thread " + thread;
        return mover == Mover.THREAD ? "thread" + who + " steps" : mover.name().toLowerCase() + ": " + what.name().toLowerCase().replace('_', ' ') + who;
    }
}
