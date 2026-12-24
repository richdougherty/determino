package nz.rd.determino.internal.engine;

import java.util.concurrent.atomic.LongAdder;

/**
 * Counts of the engine's work across every run in the JVM, for benchmarks ({@code SearchBench}) and for tests that
 * pin a cost: steps taken, and hand-offs of the baton to a parked host thread (an unpark, the expensive part of a
 * step that changes thread).
 */
public final class EngineStats {
    private EngineStats() {}

    /** Steps taken, by every run. */
    public static final LongAdder STEPS = new LongAdder();
    /** Times the baton went to a thread waiting on its carrier (an unpark). */
    public static final LongAdder HAND_OFFS = new LongAdder();
    /** Times an idle host thread of the engine woke to no work: at the end of its wait, or woken for nothing. */
    public static final LongAdder IDLE_WAKES = new LongAdder();
    /** Runs made. */
    public static final LongAdder RUNS = new LongAdder();
    /** Runs a search didn't make, or didn't count, as earlier ones showed that they would be pruned. */
    public static final LongAdder FORETOLD = new LongAdder();

    public static void reset() {
        STEPS.reset();
        HAND_OFFS.reset();
        IDLE_WAKES.reset();
        RUNS.reset();
        FORETOLD.reset();
    }
}
