package nz.rd.determino.world;

import java.util.List;

/**
 * Why nothing goes on in a world, or that something does.
 *
 * @param kind which of the reasons it is
 * @param threads the threads of a deadlock
 * @param steps the steps that are left where only time or the machines' own steps are, in the format accepted by
 *     {@link World#step}
 * @param shown the same in words, with a line for each thread that waits and for whom
 */
public record Rest(Kind kind, List<EmulatedThread> threads, List<String> steps, String shown) {
    public enum Kind {
        /** A thread can do its next step. */
        GOES,
        /** No thread is left. */
        OVER,
        /** The threads wait for one another in a circle. */
        DEADLOCK,
        /** Only time is left: the ticks in {@code steps} end the first wait of each machine. */
        TIME,
        /** No thread can go, but the machines have steps left: stores that wait, packets on their way, disk writes. */
        HELD,
        /** Threads wait for what nothing in the world brings: input, a peer, a {@code notify}. */
        WAITS
    }

    @Override
    public String toString() {
        return shown;
    }
}
