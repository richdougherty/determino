package nz.rd.determino.world;

import java.util.List;
import java.util.Optional;

/**
 * When each thread ran, and what state it was in otherwise: what {@link World#timeline} returns. Printed, it is a chart.
 *
 * @param threads each thread that was there during the history, in the order in which they started
 * @param text the chart, with one line for each thread
 */
public record Timeline(List<ThreadTimeline> threads, String text) {
    /**
     * The states of one thread from its start to its end, in order and without gaps.
     *
     * @param thread the thread
     * @param name the first name that it had
     * @param spans its states
     */
    public record ThreadTimeline(EmulatedThread thread, Optional<String> name, List<Span> spans) {}

    /**
     * Consecutive steps in which a thread was in one state.
     *
     * @param start after how many steps of the history it began
     * @param end after how many it ended
     * @param state {@code "RUNNING"} while the thread took steps, otherwise its {@link Thread.State}
     */
    public record Span(long start, long end, String state) {}

    @Override
    public String toString() {
        return text;
    }
}
